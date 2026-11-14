package dsp.ocr.worker;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Wraps a fake SQS or S3 client so that the name of every call goes into one shared list, in the order of the calls:
 * a test of "upload, then send, then delete" reads that order from it.
 */
final class CallLog {
    final List<String> calls = new CopyOnWriteArrayList<>();

    SqsClient wrap(SqsClient target) {
        return (SqsClient) proxy(SqsClient.class, target);
    }

    S3Client wrap(S3Client target) {
        return (S3Client) proxy(S3Client.class, target);
    }

    private Object proxy(Class<?> type, Object target) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (proxy, method, args) -> {
            calls.add(method.getName());
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    long count(String name) {
        return calls.stream().filter(name::equals).count();
    }
}
