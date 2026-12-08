package com.unifiedmedia.cms.plugin;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** Single-instance plugin lifetime boundary. Submission leases survive the database commit. */
@Component
public final class PluginRuntimeGate {
    private final ReentrantReadWriteLock lock=new ReentrantReadWriteLock(true);
    public final class Lease implements AutoCloseable {
        private boolean closed;
        private Lease() {}
        @Override public void close() { if(!closed){closed=true;lock.readLock().unlock();} }
    }
    public Lease borrow() {
        if(!lock.readLock().tryLock())throw busy();
        return new Lease();
    }
    public <T>T call(Supplier<T> operation) {try(var lease=borrow()){return operation.get();}}
    public <T>T submission(Supplier<T> operation) {
        var lease=borrow();
        boolean transactional=TransactionSynchronizationManager.isSynchronizationActive();
        if(transactional)TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){
            @Override public void afterCompletion(int status){lease.close();}
        });
        try{return operation.get();}finally{if(!transactional)lease.close();}
    }
    public <T>T reload(Supplier<T> operation) {
        if(lock.getReadHoldCount()>0||!lock.writeLock().tryLock())throw busy();
        try{return operation.get();}finally{lock.writeLock().unlock();}
    }
    private static PluginOperationException busy(){return new PluginOperationException("PLUGIN_RUNTIME_BUSY",HttpStatus.CONFLICT,"插件正在使用或更新，请稍后重试");}
}
