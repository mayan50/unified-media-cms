package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.StorageLoginService;
import com.unifiedmedia.cms.service.StorageService;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class StorageNodeDeletionLoginTest {
    private final StorageService storage = mock(StorageService.class);
    private final StorageLoginService logins = mock(StorageLoginService.class);
    private final StorageNodeController controller = new StorageNodeController(storage, logins);

    @Test
    void successfulRemovalCancelsOnlyThatNodesPendingLogin() {
        UUID id = UUID.randomUUID();

        assertThat(controller.deleteNode(id).getStatusCode().value()).isEqualTo(204);

        var order = inOrder(storage, logins);
        order.verify(storage).deleteNode(id);
        order.verify(logins).cancelForNode(id);
        verifyNoMoreInteractions(storage, logins);
    }

    @Test
    void referencedNodeKeepsItsPendingLoginWhenDeletionIsRejected() {
        UUID id = UUID.randomUUID();
        doThrow(new IllegalStateException("Node is referenced")).when(storage).deleteNode(id);

        assertThatThrownBy(() -> controller.deleteNode(id)).isInstanceOf(IllegalStateException.class);

        verifyNoInteractions(logins);
    }
}
