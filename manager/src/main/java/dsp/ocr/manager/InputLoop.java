package dsp.ocr.manager;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.Extender;
import dsp.ocr.common.Log;
import dsp.ocr.common.Message;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import dsp.ocr.common.Terminate;
import java.time.Duration;
import java.util.Optional;

/**
 * The input thread (design D3, D5, D9, 0022): it receives from the shared input queue only when the manager has a free
 * place, and hands what it received on. A new task goes to the pool, to the actor of its task ID; the thread never does
 * the work of a task. A {@code terminate} it handles itself, since it has no task ID.
 */
final class InputLoop implements Runnable {
    /** The wait after a failed receive (0021, 0022): one long-polling period. */
    static final Duration PAUSE_AFTER_FAILED_RECEIVE = Duration.ofSeconds(20);

    private final Queues queues;
    private final String inputQueueUrl;
    private final Tasks tasks;
    private final TaskActors actors;
    private final TaskJobs jobs;
    private final Extender extender;
    private final LaunchTime launchTime;
    private final ManagerStop stop;
    private final Sleeper sleeper;
    private final Log log;

    InputLoop(Queues queues, String inputQueueUrl, Tasks tasks, TaskActors actors, TaskJobs jobs, Extender extender,
              LaunchTime launchTime, ManagerStop stop, Sleeper sleeper, Log log) {
        this.queues = queues;
        this.inputQueueUrl = inputQueueUrl;
        this.tasks = tasks;
        this.actors = actors;
        this.jobs = jobs;
        this.extender = extender;
        this.launchTime = launchTime;
        this.stop = stop;
        this.sleeper = sleeper;
        this.log = log;
    }

    @Override
    public void run() {
        while (!stop.isStopped() && !stop.isShutdownRequested() && !Thread.currentThread().isInterrupted()) {
            try {
                tasks.acquirePlace(); // a full manager makes no receive (0001)
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            boolean placeKept = false;
            try {
                Optional<Received> received;
                // The place of the long poll belongs to no task: the shutdown does not wait for it (0008).
                tasks.pollStarted();
                try {
                    // The shared input queue carries new tasks and terminate messages; any other type is deleted (0012).
                    received = queues.receive(inputQueueUrl, NewTask.class, Terminate.class);
                } catch (Throwable e) {
                    if (!afterFailedReceive(e)) {
                        return;
                    }
                    continue;
                } finally {
                    tasks.pollEnded();
                }
                if (received.isEmpty()) {
                    continue;
                }
                Message message = received.get().message();
                if (message instanceof NewTask newTask && stop.isShutdownRequested()) {
                    // The long poll began before the shutdown did: "stops receiving" holds (0008, 0022). The task goes back to
                    // the queue at once, for another manager; its place is freed by the finally below.
                    releaseNewTask(newTask, received.get());
                } else if (message instanceof NewTask newTask) {
                    placeKept = true; // the place now belongs to the task; the start job or the end of the task gives it back
                    accept(newTask, received.get());
                } else if (message instanceof Terminate terminate && handleTerminate(terminate, received.get())) {
                    return;
                }
            } finally {
                if (!placeKept) {
                    tasks.releasePlace();
                }
            }
        }
    }

    private void releaseNewTask(NewTask newTask, Received received) {
        log.info("task " + newTask.taskId() + " was received after the shutdown started; it is released at once, for another manager");
        try {
            queues.release(inputQueueUrl, received.receiptHandle());
        } catch (Throwable e) {
            if (AwsErrors.isReceiptHandleCallError(e)) {
                log.warn("releasing the task message: the receipt handle is no longer valid, a harmless race");
            } else if (stop.stopIfWillNotChange(e, "the shared input queue")) {
                log.error("stopping: " + stop.reason() + " (releasing the message of task " + newTask.taskId() + " failed)");
            } else {
                log.error("releasing the message of task " + newTask.taskId() + " failed (" + e.getClass().getName()
                        + "); it returns by its visibility timeout", e);
            }
        }
    }

    private void accept(NewTask newTask, Received received) {
        // Extended from the receive on (0007), also while the start job waits for a thread of the pool.
        extender.register(inputQueueUrl, received.receiptHandle(), "task " + newTask.taskId());
        String handle = received.receiptHandle();
        int receiveCount = received.receiveCount();
        actors.submit(newTask.taskId(), () -> jobs.start(newTask, handle, receiveCount));
    }

    /**
     * A {@code terminate} sent before the launch is deleted and ignored; one sent at the launch time or after it starts
     * the shutdown, and is deleted after the shutdown has started, so that it does not return to the queue (0008).
     * Returns true if this thread must end.
     */
    private boolean handleTerminate(Terminate terminate, Received received) {
        boolean sentBeforeTheLaunch = received.sentTime().isBefore(launchTime.get());
        if (sentBeforeTheLaunch) {
            log.info("a terminate message of client " + terminate.clientId() + " was sent at " + received.sentTime()
                    + ", before the launch at " + launchTime.get() + "; it is deleted and ignored");
            deleteTerminate(received);
            return false;
        }
        String why = "a terminate message of client " + terminate.clientId() + " was sent at " + received.sentTime()
                + ", after the launch at " + launchTime.get();
        if (!stop.requestShutdown(why)) {
            log.info(why + "; the shutdown is already running because of: " + stop.shutdownTrigger());
        }
        deleteTerminate(received);
        return true;
    }

    private void deleteTerminate(Received received) {
        try {
            queues.delete(inputQueueUrl, received.receiptHandle());
        } catch (Throwable e) {
            if (AwsErrors.isReceiptHandleCallError(e)) {
                log.warn("deleting the terminate message: the receipt handle is no longer valid, a harmless race");
            } else if (stop.stopIfWillNotChange(e, "the shared input queue")) {
                log.error("stopping: " + stop.reason() + " (deleting the terminate message failed)");
            } else {
                log.error("deleting the terminate message failed (" + e.getClass().getName() + "); it returns to the queue", e);
            }
        }
    }

    /** Handles a failed receive. Returns false if this thread must end. */
    private boolean afterFailedReceive(Throwable e) {
        if (Thread.currentThread().isInterrupted() || stop.isStopped()) {
            return false; // the manager is ending, and the interrupt ended the long poll
        }
        if (stop.stopIfWillNotChange(e, "the shared input queue")) {
            log.error("stopping: " + stop.reason() + " (the receive failed)");
            return false;
        }
        log.error("receiving from the shared input queue failed (" + e.getClass().getName() + "); trying again in "
                + PAUSE_AFTER_FAILED_RECEIVE.toSeconds() + " seconds: " + e.getMessage());
        try {
            sleeper.sleep(PAUSE_AFTER_FAILED_RECEIVE);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        return true;
    }
}
