package ua.obs.payment.domain;
public class PaymentProblem extends RuntimeException {
    private final int httpStatus;
    private final String code;
    public PaymentProblem(int httpStatus, String code) { super(code); this.httpStatus = httpStatus; this.code = code; }
    public int httpStatus() { return httpStatus; }
    public String code() { return code; }
}
