package com.unifiedmedia.cms.storage.spi;

import java.util.Set;

/** Generic login UI declaration. Managed fields are filled by the server-side login result. */
public record StorageLoginDefinition(Set<String> methods,Set<String> managedFields,String scanHint) {
    public StorageLoginDefinition(Set<String> methods,Set<String> managedFields){this(methods,managedFields,null);}
    public StorageLoginDefinition {
        methods=Set.copyOf(methods);managedFields=Set.copyOf(managedFields);
        if(methods.isEmpty()||!Set.of("qr","cookie").containsAll(methods)||managedFields.isEmpty())
            throw new IllegalArgumentException("存储登录声明无效");
        if(scanHint!=null&&scanHint.length()>500)throw new IllegalArgumentException("登录说明过长");
    }
}
