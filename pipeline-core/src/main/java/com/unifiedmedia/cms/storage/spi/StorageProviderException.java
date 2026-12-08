package com.unifiedmedia.cms.storage.spi;
import java.util.Objects;
/** Stable failure codes cross the plugin boundary; vendor response bodies and credentials do not. */
public final class StorageProviderException extends RuntimeException {
 public enum Code { AUTH_REQUIRED,NOT_FOUND,RATE_LIMITED,SERVICE_REJECTED,CONFLICT,INVALID_RESPONSE,UNAVAILABLE,FILE_TOO_LARGE,DIRECTORY_TOO_LARGE }
 /** Transport evidence that no connection could be established; ordinary read failures remain NONE. */
 public enum ConnectionFailure { NONE,DNS_FAILURE,CONNECT_FAILED,CONNECT_TIMEOUT }
 /** Optional provider-side operation phase so host failure reporting distinguishes check-dir / create-dir / upload / verify. */
 public enum Operation { NONE,CHECK_DIRECTORY,CREATE_DIRECTORY,UPLOAD,VERIFY_TARGET }
 private final Code code;
 private final long retryAfterSeconds;
 private final ConnectionFailure connectionFailure;
 private final boolean confirmedTimeout;
 private final int httpStatus;
 private final Operation operation;
 public StorageProviderException(Code code){this(code,0);}
 public StorageProviderException(Code code,long retryAfterSeconds){this(code,retryAfterSeconds,ConnectionFailure.NONE,code.name());}
 /** Human-readable detail (e.g. provider-reported entry count) replaces the code name; routing keys off code(), not the text. */
 public StorageProviderException(Code code,String message){this(code,0,ConnectionFailure.NONE,message);}
 private StorageProviderException(Code code,long retryAfterSeconds,ConnectionFailure connectionFailure){this(code,retryAfterSeconds,connectionFailure,code.name());}
 private StorageProviderException(Code code,long retryAfterSeconds,ConnectionFailure connectionFailure,String message){this(code,retryAfterSeconds,connectionFailure,message,false,0,Operation.NONE);}
 private StorageProviderException(Code code,long retryAfterSeconds,ConnectionFailure connectionFailure,String message,boolean confirmedTimeout,int httpStatus){this(code,retryAfterSeconds,connectionFailure,message,confirmedTimeout,httpStatus,Operation.NONE);}
 private StorageProviderException(Code code,long retryAfterSeconds,ConnectionFailure connectionFailure,String message,boolean confirmedTimeout,int httpStatus,Operation operation){super(message);this.code=code;this.retryAfterSeconds=Math.max(0,Math.min(86400,retryAfterSeconds));this.connectionFailure=Objects.requireNonNull(connectionFailure);this.confirmedTimeout=confirmedTimeout;this.httpStatus=httpStatus;this.operation=Objects.requireNonNull(operation);}
 public StorageProviderException withOperation(Operation op){
  if(op==null||op==Operation.NONE||this.operation!=Operation.NONE)return this;
  return new StorageProviderException(code,retryAfterSeconds,connectionFailure,getMessage(),confirmedTimeout,httpStatus,op);
 }
 public static StorageProviderException connectionUnavailable(ConnectionFailure failure){return new StorageProviderException(Code.UNAVAILABLE,0,failure);}
 /**
  * Evidence-backed transport read timeout (2026-11-23 诊断轮：回读校验失败的真实原因被
  * {@code catch(Exception)->UNAVAILABLE} 吞掉）。与无证据的 UNAVAILABLE 不同，它授权
  * 对读取类调用做有限重试；detail 必须是静态短语，绝不携带 URL/Cookie/原始报文。
  */
 public static StorageProviderException confirmedTimeout(String safeDetail){return new StorageProviderException(Code.UNAVAILABLE,0,ConnectionFailure.NONE,safeDetail,true,0);}
 /**
  * 服务端拒绝但缺乏明确限频/鉴权证据（如无 Retry-After 的 HTTP 403/405）：
  * 仅传递数值状态码，用户可见文案由宿主 {@code StorageFailureMessages} 统一生成，绝不透出原始报文。
  */
 public static StorageProviderException serviceRejected(int httpStatus){
  String detail=httpStatus==403?"存储服务拒绝请求（HTTP 403，原因待确认，不一定是限频）"
          :httpStatus==405?"存储服务拒绝该请求方式（HTTP 405，原因待确认）"
          :"存储服务拒绝当前请求（原因待确认）";
  return new StorageProviderException(Code.SERVICE_REJECTED,0,ConnectionFailure.NONE,detail,false,httpStatus);
 }
 public Code code(){return code;}
 public long retryAfterSeconds(){return retryAfterSeconds;}
 public ConnectionFailure connectionFailure(){return connectionFailure;}
 public boolean confirmedTimeout(){return confirmedTimeout;}
 public int httpStatus(){return httpStatus;}
 public Operation operation(){return operation;}
}
