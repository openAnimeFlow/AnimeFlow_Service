package com.ligg.flowclient.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ligg.common.entity.CollectionSyncConflictEntity;
import com.ligg.common.entity.CollectionSyncTaskEntity;
import com.ligg.common.entity.UserOauthEntity;
import com.ligg.common.statuenum.BgmCollectionSyncStatus;
import com.ligg.common.statuenum.CollectionSyncItemStatus;
import com.ligg.common.statuenum.CollectionSyncOperation;
import com.ligg.common.statuenum.CollectionSyncTaskErrorCode;
import com.ligg.flowclient.mapper.CollectionSyncConflictMapper;
import com.ligg.flowclient.mapper.CollectionSyncTaskMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CollectionSyncTaskServiceTest {

    @BeforeAll
    static void initTableInfo() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, CollectionSyncConflictEntity.class);
        TableInfoHelper.initTableInfo(assistant, CollectionSyncTaskEntity.class);
    }

    private final CollectionSyncTaskMapper tasks = mock(CollectionSyncTaskMapper.class);
    private final CollectionSyncConflictMapper items = mock(CollectionSyncConflictMapper.class);
    private final BangumiOAuthTokenService tokens = mock(BangumiOAuthTokenService.class);
    private final CollectionSyncEvents events = mock(CollectionSyncEvents.class);
    private final CollectionSyncTaskService service = new CollectionSyncTaskService(
            tasks, items, mock(CollectionWriteLock.class), tokens, events);

    @Test
    void cancelledTasksHideHistoricalConflicts() {
        var cancelled = task(298L, BgmCollectionSyncStatus.CANCELLED);
        cancelled.setErrorCode(CollectionSyncTaskErrorCode.SYNC_BINDING_CHANGED);
        cancelled.setConflictCount(2);
        when(tasks.selectLatest(10L)).thenReturn(cancelled);
        when(tasks.selectOwned(10L, 298L)).thenReturn(cancelled);

        assertEquals(0, service.status(10L).getPendingConflictCount());
        var legacy = service.legacyStatus(10L);
        assertEquals(BgmCollectionSyncStatus.FAILED, legacy.getStatus());
        assertEquals(0, legacy.getPendingConflictCount());
        assertEquals(List.of(), service.conflicts(10L, 298L, 0, 20));
        assertThrows(IllegalArgumentException.class, () -> service.requireBinding(cancelled));
        assertEquals(2, cancelled.getConflictCount());
        verify(tasks, never()).updateWithStatusVersion(any());
    }

    @Test
    void dismissItemsForCancelledSubjectClosesOpenItemsAndResummarizesActiveTasks() {
        var conflict = openItem(5L, 1L, CollectionSyncItemStatus.CONFLICT);
        var failed = openItem(6L, 2L, CollectionSyncItemStatus.FAILED);
        when(items.selectList(any())).thenReturn(List.of(conflict, failed)).thenReturn(List.of());
        when(tasks.selectById(1L)).thenReturn(task(1L, BgmCollectionSyncStatus.WAITING_CONFLICT));
        when(tasks.selectById(2L)).thenReturn(task(2L, BgmCollectionSyncStatus.SUCCESS));
        when(tokens.findBangumiOauth(10L)).thenReturn(oauthWithToken());

        service.dismissItemsForCancelledSubject(10L, 42);

        @SuppressWarnings("rawtypes")
        ArgumentCaptor<LambdaUpdateWrapper> captor = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(items, times(2)).update(isNull(), captor.capture());
        for (LambdaUpdateWrapper<?> wrapper : captor.getAllValues()) {
            assertTrue(wrapper.getParamNameValuePairs().containsValue(CollectionSyncItemStatus.DONE));
            assertTrue(wrapper.getParamNameValuePairs().containsValue(CollectionSyncOperation.UNCHANGED));
        }
        // 只有仍活动的任务会重新汇总，终态任务跳过。
        verify(tasks, times(1)).updateWithStatusVersion(any());
        verify(events, times(1)).changed(10L);
    }

    @Test
    void requireBindingRejectsMissingAccessTokenWithoutCancellingTask() {
        var task = task(1L, BgmCollectionSyncStatus.RUNNING);
        // 绑定记录存在但没有令牌：属于需要重新授权，不是“可以匿名继续”。
        when(tokens.findBangumiOauth(10L)).thenReturn(oauth());

        assertThrows(com.ligg.common.exception.BangumiAuthorizationException.class,
                () -> service.requireBinding(task));
        verify(tasks, never()).updateWithStatusVersion(any());
    }

    @Test
    void requireBindingReturnsOauthWithAccessToken() {
        var task = task(1L, BgmCollectionSyncStatus.RUNNING);
        var bound = oauth();
        bound.setAccessToken("user-bound-token");
        when(tokens.findBangumiOauth(10L)).thenReturn(bound);

        assertSame(bound, service.requireBinding(task));
    }

    @Test
    void dismissItemsForCancelledSubjectIsNoOpWithoutOpenItems() {
        when(items.selectList(any())).thenReturn(List.of());

        service.dismissItemsForCancelledSubject(10L, 42);

        verify(items, never()).update(any(), any());
        verify(tasks, never()).updateWithStatusVersion(any());
        verify(events, never()).changed(any());
    }

    private static CollectionSyncConflictEntity openItem(long id, long taskId, CollectionSyncItemStatus status) {
        var item = new CollectionSyncConflictEntity();
        item.setId(id);
        item.setTaskId(taskId);
        item.setUserId(10L);
        item.setSubjectId(42);
        item.setStatus(status);
        item.setDesiredPayload("{\"type\":3}");
        item.setSelectedType(3);
        item.setErrorCode("STALE_CONFLICT");
        return item;
    }

    private static CollectionSyncTaskEntity task(long id, BgmCollectionSyncStatus status) {
        var task = new CollectionSyncTaskEntity();
        task.setId(id);
        task.setUserId(10L);
        task.setSubjectType(2);
        task.setOauthId(8L);
        task.setBgmAccountUid(99L);
        task.setStatus(status);
        task.setStatusVersion(1L);
        return task;
    }

    private static UserOauthEntity oauth() {
        var oauth = new UserOauthEntity();
        oauth.setId(8L);
        oauth.setPlatformUid(99L);
        return oauth;
    }

    private static UserOauthEntity oauthWithToken() {
        var oauth = oauth();
        oauth.setAccessToken("user-bound-token");
        return oauth;
    }
}
