package com.unifiedmedia.cms.pipeline.spi;
public final class WebSearchCapabilityException extends RuntimeException {
    public enum Code {CONFIGURATION,CANCELLED,UNCERTAIN,INVALID_RESPONSE}
    private final Code code;
    public WebSearchCapabilityException(Code code){super(switch(code){case CONFIGURATION->"搜索能力配置或运行身份不可用，请检查配置后重新发起整理";case CANCELLED->"搜索已取消";case UNCERTAIN->"此前搜索尚未确定完成，为避免重复消耗，请重新发起整理";case INVALID_RESPONSE->"搜索结果无法读取，未再次请求搜索服务";});this.code=code;}
    public Code code(){return code;}
}
