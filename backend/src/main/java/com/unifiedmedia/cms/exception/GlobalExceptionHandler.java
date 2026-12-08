package com.unifiedmedia.cms.exception;

import com.unifiedmedia.cms.security.resolve.SecretConfigWriteException;
import com.unifiedmedia.cms.security.resolve.SecretConfigErrorCode;
import com.unifiedmedia.cms.plugin.PluginOperationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.MissingRequestValueException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.util.Map;
import java.util.Locale;
import java.util.NoSuchElementException;

/**
 * 全局异常处理器 — 统一错误响应格式为 { "error": string, "message": string }
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.class)
    public ResponseEntity<Map<String,Object>> handleCoverBackground(
            com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException failure) {
        var status=failure.state()==com.unifiedmedia.cms.content.cover.CoverBackgroundStorage.ResourceException.State.UNAVAILABLE
            ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(Map.of("error","Cover Background Unavailable",
            "code","COVER_BACKGROUND_"+failure.state().name(),"message",failure.getMessage()));
    }

    @ExceptionHandler(com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException.class)
    public ResponseEntity<Map<String, Object>> handleRemoteArtifact(
            com.unifiedmedia.cms.pipeline.fetch.RemoteFetchException ignored) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "error", "Resource Download Failed", "code", "REMOTE_ARTIFACT_FETCH_FAILED",
                "message", "来源文件下载失败，原成果已保留，请稍后重试或更换来源"));
    }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> handleMissingResource(
            org.springframework.web.servlet.resource.NoResourceFoundException ignored) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "error", "Not Found", "message", "请求的资源不存在"));
    }

    @ExceptionHandler(com.unifiedmedia.cms.pipeline.spi.MetadataSourceException.class)
    public ResponseEntity<Map<String, Object>> handleMetadataSource(
            com.unifiedmedia.cms.pipeline.spi.MetadataSourceException e) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of(
                "error", "Metadata Source Failed", "code", "METADATA_SOURCE_" + e.getReason().name(),
                "message", e.getMessage()));
    }

    @ExceptionHandler(PluginOperationException.class)
    public ResponseEntity<Map<String, Object>> handlePluginOperation(PluginOperationException e) {
        return ResponseEntity.status(e.getStatus()).body(Map.of(
                "error", "Plugin Operation Failed",
                "code", e.getCode(),
                "message", e.getMessage() != null ? e.getMessage() : "插件操作失败"
        ));
    }

    @ExceptionHandler(SecretConfigWriteException.class)
    public ResponseEntity<Map<String, Object>> handleSecretConfigWrite(SecretConfigWriteException e) {
        SecretConfigErrorCode code = e.getErrorCode();
        HttpStatus status = switch (code) {
            case MASTER_KEY_UNAVAILABLE, PERSISTENCE_FAILURE, MISSING_MANAGED_SECRET ->
                    HttpStatus.SERVICE_UNAVAILABLE;
            case UNEXPECTED_FAILURE -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> HttpStatus.BAD_REQUEST;
        };
        String message = status == HttpStatus.INTERNAL_SERVER_ERROR
                ? "敏感配置处理失败"
                : (e.getMessage() != null ? e.getMessage() : "敏感配置无法安全保存");
        return ResponseEntity.status(status).body(Map.of(
                "error", status.getReasonPhrase(),
                "code", code.name(),
                "message", message
        ));
    }

    @ExceptionHandler(com.unifiedmedia.cms.storage.spi.StorageProviderException.class)
    public ResponseEntity<Map<String,Object>> handleStorageProvider(com.unifiedmedia.cms.storage.spi.StorageProviderException failure){
        var code=failure.code();
        var status=switch(code){case AUTH_REQUIRED,CONFLICT->HttpStatus.CONFLICT;case NOT_FOUND->HttpStatus.NOT_FOUND;case RATE_LIMITED->HttpStatus.TOO_MANY_REQUESTS;case INVALID_RESPONSE,SERVICE_REJECTED->HttpStatus.BAD_GATEWAY;case UNAVAILABLE->HttpStatus.SERVICE_UNAVAILABLE;case FILE_TOO_LARGE,DIRECTORY_TOO_LARGE->HttpStatus.UNPROCESSABLE_ENTITY;};
        String message=com.unifiedmedia.cms.pipeline.storage.StorageFailureMessages.message(failure);
        var response=ResponseEntity.status(status);if(code==com.unifiedmedia.cms.storage.spi.StorageProviderException.Code.RATE_LIMITED&&failure.retryAfterSeconds()>0)response.header("Retry-After",String.valueOf(failure.retryAfterSeconds()));
        return response.body(Map.of("code","STORAGE_"+code.name(),"message",message));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException e) {
        String message = e.getMessage() != null ? e.getMessage() : "Invalid argument";
        // 含 "not found" 的参数异常语义上是资源不存在，返回 404
        HttpStatus status = message.toLowerCase(Locale.ROOT).contains("not found")
                ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(Map.of(
                "error", status == HttpStatus.NOT_FOUND ? "Not Found" : "Bad Request",
                "message", message
        ));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalState(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "Conflict",
                "message", e.getMessage() != null ? e.getMessage() : "Illegal state"
        ));
    }

    /** 资料缓存未命中且正式位置不可取：明确 409，不伪装空资料或空资源。 */
    @ExceptionHandler(com.unifiedmedia.cms.library.service.MetadataUnavailableException.class)
    public ResponseEntity<Map<String, Object>> handleMetadataUnavailable(
            com.unifiedmedia.cms.library.service.MetadataUnavailableException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "Metadata Unavailable",
                "message", e.getMessage() != null ? e.getMessage() : "资料未缓存且正式位置不可用"
        ));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatus(ResponseStatusException e) {
        HttpStatus status = HttpStatus.resolve(e.getStatusCode().value());
        return ResponseEntity.status(e.getStatusCode()).body(Map.of(
                "error", status != null ? status.getReasonPhrase() : e.getStatusCode().toString(),
                "message", e.getReason() != null ? e.getReason() : "Error"
        ));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .reduce((a, b) -> a + "; " + b)
                .orElse("Validation failed");
        return ResponseEntity.badRequest().body(Map.of(
                "error", "Validation Error",
                "message", message
        ));
    }

    @ExceptionHandler(MissingRequestValueException.class)
    public ResponseEntity<Map<String, Object>> handleMissingRequestValue(MissingRequestValueException e) {
        return ResponseEntity.badRequest().body(Map.of(
                "error", "Bad Request",
                "message", e.getMessage() != null ? e.getMessage() : "Missing required request parameter"
        ));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, Object>> handleNoSuchElement(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "error", "Not Found",
                "message", e.getMessage() != null ? e.getMessage() : "Resource not found"
        ));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        String paramName = e.getName();
        String detail = e.getMessage() != null ? e.getMessage() : "Invalid parameter type";
        return ResponseEntity.badRequest().body(Map.of(
                "error", "Bad Request",
                "message", "参数 '" + paramName + "' 格式无效: " + detail
        ));
    }

    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<Map<String, Object>> handleMissingPart(MissingServletRequestPartException e) {
        return ResponseEntity.badRequest().body(Map.of(
                "error", "Bad Request",
                "message", "缺少必需的请求部分: " + e.getRequestPartName()
        ));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleMaxUploadSize(MaxUploadSizeExceededException e) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of(
                "error", "Payload Too Large",
                "message", "文件大小超出限制"
        ));
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<Map<String, Object>> handleOptimisticLock(OptimisticLockingFailureException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "Conflict",
                "message", "数据已被其他操作修改，请刷新后重试"
        ));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> handleDataIntegrity(DataIntegrityViolationException e) {
        String message = e.getMessage() != null ? e.getMessage() : "Data integrity violation";
        String detail = message.toLowerCase(Locale.ROOT);
        // 外键引用与唯一约束是两类不同的失败：删除被引用记录时不能误报成“数据唯一性冲突”。
        String userMessage;
        if (detail.contains("foreign key constraint") || detail.contains("violates foreign key")
                || detail.contains("is still referenced") || detail.contains("23503")) {
            userMessage = "数据仍被其他记录引用，请先解除关联后再删除";
        } else if (detail.contains("duplicate key") || detail.contains("unique constraint") || detail.contains("23505")) {
            userMessage = "名称已存在，请使用不同的名称";
        } else {
            userMessage = "数据完整性约束未满足，请核对输入后重试";
        }
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "Conflict",
                "message", userMessage
        ));
    }

    @ExceptionHandler(com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException.class)
    public ResponseEntity<Map<String, Object>> handlePipelineSecretResolution() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "error", "Credential Unavailable",
                "message", "凭据不可用，请检查主密钥及对应插件或连接的凭据配置后重试"
        ));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGeneric(Exception e) {
        // Diagnose linkage/provider failures without logging messages, request data or bodies.
        Throwable root = e;
        for (int depth = 0; depth < 16 && root.getCause() != null && root.getCause() != root; depth++)
            root = root.getCause();
        StackTraceElement origin = root.getStackTrace().length == 0 ? null : root.getStackTrace()[0];
        log.error("Unhandled exception type={} rootType={} origin={}", e.getClass().getSimpleName(),
                root.getClass().getSimpleName(), origin, e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "error", "Internal Server Error",
                "message", "发生内部错误，请稍后重试"
        ));
    }
}
