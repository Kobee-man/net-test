package edu.mailpractice;

public class ApiError extends RuntimeException {
    public final int status;
    public ApiError(int status, String message) { super(message); this.status = status; }
    public static ApiError bad(String message) { return new ApiError(400, message); }
    public static ApiError missing() { return new ApiError(404, "内容不存在或无权访问"); }
}
