package dsp.ocr.common;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Wraps a fake SQS or S3 client so that the name of every call goes into one shared list, in the order of the calls:
 * a test of "send the done message, then delete the task message" reads that order from it. Each entry is the name of
 * the method, and for SQS a message call also names its queue: {@code sendMessage:<queue name>}.
 */
public final class CallLog {
    public final List<String> calls = new CopyOnWriteArrayList<>();

    public SqsClient wrap(SqsClient target) {
        return (SqsClient) proxy(SqsClient.class, target);
    }

    public S3Client wrap(S3Client target) {
        return (S3Client) proxy(S3Client.class, target);
    }

    private Object proxy(Class<?> type, Object target) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            calls.add(method.getName() + queueOf(args));
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    private static String queueOf(Object[] args) {
        if (args != null && args.length == 1) {
            String url = null;
            if (args[0] instanceof software.amazon.awssdk.services.sqs.model.SendMessageRequest r) {
                url = r.queueUrl();
            } else if (args[0] instanceof software.amazon.awssdk.services.sqs.model.DeleteMessageRequest r) {
                url = r.queueUrl();
            } else if (args[0] instanceof software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest r) {
                url = r.queueUrl();
            }
            if (url != null) {
                return ":" + url.substring(url.lastIndexOf('/') + 1);
            }
        }
        return "";
    }

    /** How many calls were made to the method (the name without the queue). */
    public long count(String name) {
        return calls.stream().filter(c -> c.equals(name) || c.startsWith(name + ":")).count();
    }

    /** The calls of the method on the queue with that name, in order. */
    public List<String> callsOn(String method, String queueName) {
        return calls.stream().filter((method + ":" + queueName)::equals).toList();
    }

    /** The index of the first call that equals the entry, or -1. */
    public int firstIndexOf(String entry) {
        return calls.indexOf(entry);
    }

    /** The index of the last call that equals the entry, or -1. */
    public int lastIndexOf(String entry) {
        return calls.lastIndexOf(entry);
    }
}
