package vn.rikkei.helpdesk.ai;

/** Lỗi khi LLM trả về nội dung không đọc được hoặc sai cấu trúc JSON (502 AI_BAD_OUTPUT). */
public class AiBadOutputException extends RuntimeException {
    public AiBadOutputException(String message) {
        super(message);
    }
}
