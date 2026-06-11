package com.hmdp.utils.kafka;

public final class KafkaMessageExceptions {

    private KafkaMessageExceptions() {
    }

    public static class BizException extends RuntimeException {
        public BizException(String message) {
            super(message);
        }
    }

    public static class RetryableException extends RuntimeException {
        public RetryableException(String message, Throwable cause) {
            super(message, cause);
        }

        public RetryableException(String message) {
            super(message);
        }
    }
}
