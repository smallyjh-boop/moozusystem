package cn.iocoder.yudao.framework.rules;

/** 计价引擎的业务错误。code 与 Go 实现一一对应，共享用例按 code 断言。 */
public final class RuleException extends RuntimeException {
    private final String code;

    public RuleException(String code, String message) {
        super(code + ": " + message);
        this.code = code;
    }

    public RuleException(String code, String message, Throwable cause) {
        super(code + ": " + message, cause);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
