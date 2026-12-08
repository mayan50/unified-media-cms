package com.unifiedmedia.cms.security.resolve;

import com.unifiedmedia.cms.security.SecretCipher;

import java.util.Arrays;

/**
 * 临时密钥值容器（SEC-01B.3）— AutoCloseable，close 时 best-effort 清零内部字节。
 * <p>
 * 生命周期约定：
 * <ul>
 *   <li>内部只保存 byte[]，不保存原始 String；</li>
 *   <li>构造时对输入数组防御性复制（调用方数组不被持有也不被修改）；</li>
 *   <li>{@link #copyBytes()} 返回新副本，调用方负责用后清零；</li>
 *   <li>{@link #close()} 清零内部数组，幂等；</li>
 *   <li>close 后再读取抛固定 {@link IllegalStateException}，不返回被清零的内部数组；</li>
 *   <li>{@code toString()} 只输出关闭状态与来源类型，绝不含明文/数组/引用/UUID/变量名。</li>
 * </ul>
 * <p><b>如实声明：Java 内存清零是 best effort</b>——GC/字符串驻留等因素使 JVM 无法保证
 * 绝对擦除，只能尽力缩短敏感数据在内存中的存留时间。不覆盖 equals/hashCode
 * （不按明文内容比较）。</p>
 */
public final class ResolvedSecret implements AutoCloseable {

    /** 来源类型（非敏感元信息）。 */
    public enum Source {
        /** 环境变量。 */
        ENV,
        /** 托管密钥库。 */
        MANAGED
    }

    private byte[] value;
    private final Source source;

    private ResolvedSecret(byte[] copiedValue, Source source) {
        this.value = copiedValue;
        this.source = source;
    }

    /**
     * 创建临时密钥值：对输入数组防御性复制；输入不得为 null/空。
     *
     * @throws IllegalArgumentException 输入 null 或空
     */
    public static ResolvedSecret of(byte[] value, Source source) {
        if (value == null || value.length == 0) {
            throw new IllegalArgumentException("临时密钥值不能为空");
        }
        if (value.length > SecretCipher.MAX_PLAINTEXT_BYTES) {
            throw new IllegalArgumentException("临时密钥值超过大小上限");
        }
        if (source == null) {
            throw new IllegalArgumentException("临时密钥值来源不能为空");
        }
        return new ResolvedSecret(Arrays.copyOf(value, value.length), source);
    }

    /** 来源类型（非敏感）。 */
    public Source getSource() {
        return source;
    }

    /** 是否已关闭（不含内容信息）。 */
    public boolean isClosed() {
        return value == null;
    }

    /**
     * 返回内部内容的新副本。调用方负责用后清零。
     *
     * @throws IllegalStateException 已关闭
     */
    public byte[] copyBytes() {
        byte[] current = requireOpen();
        return Arrays.copyOf(current, current.length);
    }

    /**
     * 清零内部数组并标记关闭。幂等：重复调用安全。
     * （best effort：Java 无法保证 GC 前的绝对擦除。）
     */
    @Override
    public void close() {
        byte[] current = value;
        value = null;
        if (current != null) {
            Arrays.fill(current, (byte) 0);
        }
    }

    private byte[] requireOpen() {
        if (value == null) {
            throw new IllegalStateException("临时密钥值已关闭，不能再读取");
        }
        return value;
    }

    /** 只输出关闭状态与来源类型（非敏感）。 */
    @Override
    public String toString() {
        return "ResolvedSecret{source=" + source + ", closed=" + (value == null) + "}";
    }
}
