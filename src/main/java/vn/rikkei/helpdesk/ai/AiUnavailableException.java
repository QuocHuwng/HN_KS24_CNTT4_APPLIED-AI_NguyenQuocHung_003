package vn.rikkei.helpdesk.ai;

/** Lỗi khi không gọi được dịch vụ LLM, LLM báo lỗi HTTP hoặc quá thời gian chờ (503 AI_UNAVAILABLE). */
public class AiUnavailableException extends RuntimeException {
    public AiUnavailableException(String message) {
        super(message);
    }
}
