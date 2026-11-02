package cn.aiedge.base.vo;

import java.util.HashMap;
import java.util.Map;

/**
 * 统一响应结果
 * 使用 Java 17 Sealed Interface
 * 
 * @author AI-Ready Team
 * @since 1.0.0
 */
public sealed interface Result<T> permits Result.Success, Result.Failure {

    /**
     * 成功响应
     */
    record Success<T>(int code, String message, T data) implements Result<T> {
        public Success(T data) {
            this(200, "操作成功", data);
        }

        public Success(String message, T data) {
            this(200, message, data);
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new HashMap<>();
            map.put("code", code);
            map.put("message", message);
            map.put("data", data);
            return map;
        }
    }

    /**
     * 失败响应
     */
    record Failure<T>(int code, String message, T data, String errorCode) implements Result<T> {
        public Failure(String message) {
            this(500, message, null, null);
        }

        public Failure(int code, String message) {
            this(code, message, null, null);
        }

        public Failure(String errorCode, int code, String message) {
            this(code, message, null, errorCode);
        }

        @Override
        public Map<String, Object> toMap() {
            Map<String, Object> map = new HashMap<>();
            map.put("code", code);
            map.put("message", message);
            map.put("data", data);
            if (errorCode != null) {
                map.put("errorCode", errorCode);
            }
            return map;
        }
    }

    /**
     * 转换为Map
     */
    Map<String, Object> toMap();

    /**
     * 快捷成功方法
     */
    static <T> Result<T> ok(T data) {
        return new Success<>(data);
    }

    /**
     * 快捷成功方法
     */
    static <T> Result<T> ok(String message, T data) {
        return new Success<>(message, data);
    }

    /**
     * 快捷成功方法（无参数）
     */
    static <T> Result<T> ok() {
        return new Success<>(null);
    }

    /**
     * 快捷失败方法
     */
    static <T> Result<T> fail(String message) {
        return new Failure<>(message);
    }

    /**
     * 快捷失败方法
     */
    static <T> Result<T> fail(int code, String message) {
        return new Failure<>(code, message);
    }

    /** 带稳定字符串错误码的失败响应。 */
    static <T> Result<T> fail(String errorCode, int code, String message) {
        return new Failure<>(errorCode, code, message);
    }

    /**
     * 快捷成功方法（兼容其他模块）
     */
    static <T> Result<T> success() {
        return new Success<>(null);
    }

    /**
     * 快捷成功方法（兼容其他模块）
     */
    static <T> Result<T> success(T data) {
        return new Success<>(data);
    }

    /**
     * 快捷成功方法（兼容其他模块）
     */
    static <T> Result<T> success(String message, T data) {
        return new Success<>(message, data);
    }

    /**
     * 快捷失败方法（兼容其他模块）
     */
    static <T> Result<T> error(String message) {
        return new Failure<>(message);
    }

    /**
     * 快捷失败方法（兼容其他模块）
     */
    static <T> Result<T> error(int code, String message) {
        return new Failure<>(code, message);
    }
}
