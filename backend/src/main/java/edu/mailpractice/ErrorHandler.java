package edu.mailpractice;

import org.slf4j.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import java.time.format.DateTimeParseException;
import java.util.Map;

@RestControllerAdvice
public class ErrorHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ErrorHandler.class);
    @ExceptionHandler(ApiError.class) public ResponseEntity<?> api(ApiError error) { return response(error.status, error.getMessage()); }
    @ExceptionHandler(MethodArgumentNotValidException.class) public ResponseEntity<?> validation(MethodArgumentNotValidException error) { return response(400, "输入为空、格式有误或超过长度限制"); }
    @ExceptionHandler({DateTimeParseException.class, HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<?> bad(Exception error) { return response(400, "请求格式有误"); }
    @ExceptionHandler(MaxUploadSizeExceededException.class) public ResponseEntity<?> size(Exception error) { return response(413, "附件超过上传大小限制"); }
    @ExceptionHandler(DataIntegrityViolationException.class) public ResponseEntity<?> duplicate(Exception error) { return response(409, "数据重复或违反约束，请检查输入"); }
    @ExceptionHandler(Exception.class) public ResponseEntity<?> unexpected(Exception error) {
        LOG.error("API operation failed", error); return response(500, "操作未完成，请稍后重试");
    }
    private ResponseEntity<?> response(int status, String message) { return ResponseEntity.status(status).body(Map.of("message", message)); }
}
