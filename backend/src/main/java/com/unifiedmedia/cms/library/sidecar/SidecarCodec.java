package com.unifiedmedia.cms.library.sidecar;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import org.springframework.stereotype.Component;

/**
 * 三层伴生元数据编解码器（统一 NON_EMPTY 省略空值/空集合，保证落盘文件简洁清爽）。
 */
@Component
public class SidecarCodec {

    private final ObjectMapper mapper = new ObjectMapper()
            .setSerializationInclusion(JsonInclude.Include.NON_EMPTY)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(SerializationFeature.INDENT_OUTPUT);

    public byte[] writeWork(WorkSidecar work) {
        return write(work, "work.json");
    }

    public byte[] writeGroup(GroupSidecar group) {
        return write(group, "group.json");
    }

    public byte[] writeItem(ItemSidecar item) {
        return write(item, "item.json");
    }

    public WorkSidecar readWork(byte[] bytes) {
        try {
            WorkSidecar work = mapper.readValue(bytes, WorkSidecar.class);
            if (!WorkSidecar.SCHEMA.equals(work.schema()) || work.version() > WorkSidecar.CURRENT_VERSION) {
                throw new IllegalArgumentException("不支持的作品伴生文件版本: " + work.schema() + " v" + work.version());
            }
            return work;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("work.json 反序列化失败", e);
        }
    }

    public GroupSidecar readGroup(byte[] bytes) {
        try {
            GroupSidecar group = mapper.readValue(bytes, GroupSidecar.class);
            if (!GroupSidecar.SCHEMA.equals(group.schema()) || group.version() > GroupSidecar.CURRENT_VERSION) {
                throw new IllegalArgumentException("不支持的分组伴生文件版本: " + group.schema() + " v" + group.version());
            }
            return group;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("group.json 反序列化失败", e);
        }
    }

    public ItemSidecar readItem(byte[] bytes) {
        try {
            ItemSidecar item = mapper.readValue(bytes, ItemSidecar.class);
            if (!ItemSidecar.SCHEMA.equals(item.schema()) || item.version() > ItemSidecar.CURRENT_VERSION) {
                throw new IllegalArgumentException("不支持的条目伴生文件版本: " + item.schema() + " v" + item.version());
            }
            return item;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("item.json 反序列化失败", e);
        }
    }

    public String sha256(byte[] bytes) {
        return DigestUtil.computeBytesHash(bytes);
    }

    private byte[] write(Object value, String label) {
        try {
            return mapper.writeValueAsBytes(value);
        } catch (Exception e) {
            throw new IllegalStateException(label + " 序列化失败", e);
        }
    }
}
