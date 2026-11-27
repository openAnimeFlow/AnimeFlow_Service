package com.ligg.flowclient.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.ligg.api.bangumiapi.BangumiClient;
import com.ligg.common.entity.*;
import com.ligg.common.statuenum.BgmCollectionSyncStatus;
import com.ligg.common.statuenum.CollectionSyncItemStatus;
import com.ligg.common.statuenum.CollectionSyncTaskErrorCode;
import com.ligg.common.thirdparty.bangumi.response.UserCollectionsDto;
import com.ligg.flowclient.mapper.*;
import com.ligg.common.statuenum.CollectionSyncPhase;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class UserBgmCollectionSyncRunnerTest {
    final CollectionSyncTaskMapper taskMapper=mock(CollectionSyncTaskMapper.class);
    final CollectionSyncConflictMapper items=mock(CollectionSyncConflictMapper.class);
    final UserBgmCollectionMapper collections=mock(UserBgmCollectionMapper.class);
    final CollectionSyncTaskService tasks=mock(CollectionSyncTaskService.class);
    final CollectionSyncItemExecutor executor=mock(CollectionSyncItemExecutor.class);
    final CollectionWriteLock locks=mock(CollectionWriteLock.class);
    final BangumiOAuthExecutor oauth=mock(BangumiOAuthExecutor.class);
    final BangumiClient client=mock(BangumiClient.class);
    final UserBgmCollectionSyncRunner runner=new UserBgmCollectionSyncRunner(taskMapper,items,collections,tasks,executor,locks,oauth,client);
    final CollectionSyncTaskEntity task=new CollectionSyncTaskEntity();
    final List<CollectionSyncConflictEntity> staged=new ArrayList<>();

    @BeforeAll
    static void initTableInfo() {
        var assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, CollectionSyncTaskEntity.class);
        TableInfoHelper.initTableInfo(assistant, CollectionSyncConflictEntity.class);
        TableInfoHelper.initTableInfo(assistant, UserBgmCollectionEntity.class);
    }

    @SuppressWarnings("unchecked")
    UserBgmCollectionSyncRunnerTest() {
        task.setId(1L); task.setUserId(10L); task.setSubjectType(2);
        task.setStatus(BgmCollectionSyncStatus.QUEUED); task.setPhase(CollectionSyncPhase.SCANNING);
        when(taskMapper.selectById(1L)).thenReturn(task);
        when(locks.execute(anyLong(),anyInt(),any())).thenAnswer(i -> ((Supplier<?>)i.getArgument(2)).get());
        when(tasks.requireBinding(task)).thenReturn(new UserOauthEntity());
        when(oauth.execute(any(UserOauthEntity.class),any())).thenAnswer(i -> ((Function<String,?>)i.getArgument(1)).apply("token"));
        doAnswer(i -> {
            List<CollectionSyncConflictEntity> batch = i.getArgument(1);
            for (var item : batch) {
                item.setId((long) staged.size() + 1);
                item.setStatus(CollectionSyncItemStatus.PLANNED);
                staged.add(item);
            }
            return null;
        }).when(items).upsertPlan(eq(task), anyList());
        when(items.selectRunnable(eq(1L), any())).thenAnswer(i -> {
            LocalDateTime now = i.getArgument(1);
            return staged.stream()
                    .filter(item -> !CollectionSyncFailurePolicy.isTerminal(item))
                    .filter(item -> item.getNextRetryAt() == null || !item.getNextRetryAt().isAfter(now))
                    .toList();
        });
        var empty=new UserCollectionsDto(); empty.setData(List.of()); empty.setTotal(0);
        when(client.getMeCollections(anyString(),eq(2),anyInt(),eq(50),anyInt())).thenReturn(empty);
    }

    @Test void stagesFullUnionBeforeApplyingAndDoesNotDeleteOtherTypes() {
        var local=new UserBgmCollectionEntity(); local.setSubjectId(42); local.setSubjectType(2);
        when(collections.selectList(any())).thenReturn(List.of(local));
        runner.runTask(1L);
        assertEquals(42,staged.get(0).getSubjectId());
        verify(executor).execute(task,staged.get(0));
        verify(collections,never()).delete(any(com.baomidou.mybatisplus.core.conditions.Wrapper.class));
        verify(tasks).finishPass(task);
    }
    @Test void scanPersistsListSnapshotAndAcceptsMissingInterest() {
        var remote=new UserCollectionsDto.Item(); remote.setId(42); remote.setType(2);
        var page=new UserCollectionsDto(); page.setData(List.of(remote)); page.setTotal(1);
        when(client.getMeCollections("token",2,1,50,0)).thenReturn(page);
        when(executor.scanSnapshot(remote)).thenReturn("{\"id\":42,\"type\":2}");
        runner.runTask(1L);
        assertEquals(1,staged.size());
        assertEquals("{\"id\":42,\"type\":2}",staged.get(0).getScanSnapshot());
        verify(executor).execute(task,staged.get(0));
        verify(client,never()).getSubject(anyInt(),anyString());
    }

    @Test void locallyCancelledCollectionIsExcludedFromSyncUnion() {
        var cancelled=new UserBgmCollectionEntity();
        cancelled.setSubjectId(42); cancelled.setSubjectType(2); cancelled.setType(UserBgmCollectionEntity.TYPE_CANCELLED);
        var active=new UserBgmCollectionEntity();
        active.setSubjectId(43); active.setSubjectType(2); active.setType(2);
        when(collections.selectList(any())).thenReturn(List.of(cancelled,active));
        var remote42=new UserCollectionsDto.Item(); remote42.setId(42); remote42.setType(2);
        var remote43=new UserCollectionsDto.Item(); remote43.setId(43); remote43.setType(2);
        var page=new UserCollectionsDto(); page.setData(List.of(remote42,remote43)); page.setTotal(2);
        when(client.getMeCollections("token",2,1,50,0)).thenReturn(page);
        when(executor.scanSnapshot(any())).thenReturn("{}");

        runner.runTask(1L);

        assertTrue(staged.stream().noneMatch(item -> Integer.valueOf(42).equals(item.getSubjectId())),
                "已取消的收藏不应进入同步明细");
        assertTrue(staged.stream().anyMatch(item -> Integer.valueOf(43).equals(item.getSubjectId())),
                "未取消的本地收藏仍应进入同步明细");
    }

    @Test void recoveringScanSkipsOtherSubjectTypesAndAdvancesUsingRawPageSize() {
        task.setStatus(BgmCollectionSyncStatus.PARTIAL_FAILED);
        task.setErrorCode(CollectionSyncTaskErrorCode.SYNC_RETRY_REQUIRED);
        task.setHeartbeatAt(LocalDateTime.now().minusMinutes(2));

        var local = new UserBgmCollectionEntity();
        local.setSubjectId(550295);
        local.setSubjectType(2);
        when(collections.selectList(any())).thenReturn(List.of(local));

        var otherType = new UserCollectionsDto.Item();
        otherType.setId(550295);
        otherType.setType(6);
        var firstPage = new UserCollectionsDto();
        firstPage.setTotal(2);
        firstPage.setData(List.of(otherType));
        when(client.getMeCollections("token", 2, 2, 50, 0)).thenReturn(firstPage);

        var anime = new UserCollectionsDto.Item();
        anime.setId(42);
        anime.setType(2);
        var secondPage = new UserCollectionsDto();
        secondPage.setTotal(2);
        secondPage.setData(List.of(anime));
        when(client.getMeCollections("token", 2, 2, 50, 1)).thenReturn(secondPage);

        runner.runTask(1L);

        assertEquals(List.of(42), staged.stream().map(CollectionSyncConflictEntity::getSubjectId).toList());
        verify(executor, never()).scanSnapshot(otherType);
        verify(executor).execute(task, staged.getFirst());
        verify(tasks).finishPass(task);
    }

    @Test void schedulerRecoversTaskWithoutClientOrAsyncDispatch() {
        task.setPhase(CollectionSyncPhase.APPLYING); task.setStatus(BgmCollectionSyncStatus.RUNNING);
        var pending=new CollectionSyncConflictEntity(); pending.setStatus(CollectionSyncItemStatus.APPLY_PENDING); staged.add(pending);
        when(taskMapper.selectRecoverable(any(), any())).thenReturn(List.of(task));
        runner.recover();
        verify(executor).execute(task,pending);
        verify(client,never()).getMeCollections(anyString(),anyInt(),anyInt(),anyInt(),anyInt());
    }
    @Test void completedItemsDoNotRepeatBindingQueries() {
        task.setPhase(CollectionSyncPhase.RESOLVING); task.setStatus(BgmCollectionSyncStatus.RUNNING);
        for (int i=0;i<194;i++) {
            var done=new CollectionSyncConflictEntity(); done.setStatus(CollectionSyncItemStatus.DONE); staged.add(done);
        }
        var pending=new CollectionSyncConflictEntity(); pending.setStatus(CollectionSyncItemStatus.RESOLUTION_PENDING); staged.add(pending);
        runner.runTask(1L);
        verify(tasks).requireBinding(task); // The executor checks again under the subject lock.
        verify(executor).execute(task,pending);
        verifyNoMoreInteractions(executor);
    }

    @Test void goneSubjectPersistsTerminalFailure() {
        task.setPhase(CollectionSyncPhase.APPLYING); task.setStatus(BgmCollectionSyncStatus.RUNNING);
        var item=new CollectionSyncConflictEntity();
        item.setStatus(CollectionSyncItemStatus.APPLY_PENDING); item.setSubjectId(480427); item.setTaskId(1L);
        staged.add(item);
        doThrow(new com.ligg.common.exception.BangumiResourceGoneException(404,"subject not found",null))
                .when(executor).execute(task,item);

        runner.runTask(1L);

        var failure = persistedFailure();
        assertTrue(failure.containsValue(CollectionSyncItemStatus.FAILED));
        assertTrue(failure.containsValue(CollectionSyncFailurePolicy.SUBJECT_GONE));
        assertTrue(failure.containsValue(null));
        verify(tasks).finishPass(task);
    }

    @Test void retryableFailurePersistsBackoff() {
        task.setPhase(CollectionSyncPhase.APPLYING); task.setStatus(BgmCollectionSyncStatus.RUNNING);
        var item=new CollectionSyncConflictEntity();
        item.setStatus(CollectionSyncItemStatus.APPLY_PENDING); item.setSubjectId(43); item.setTaskId(1L);
        staged.add(item);
        doThrow(new IllegalStateException("timeout")).when(executor).execute(task,item);

        runner.runTask(1L);

        var failure = persistedFailure();
        assertTrue(failure.containsValue(CollectionSyncItemStatus.FAILED));
        assertTrue(failure.containsValue(CollectionSyncFailurePolicy.RETRY_REQUIRED));
        assertTrue(failure.containsValue(1));
        assertTrue(failure.values().stream().anyMatch(value -> value instanceof LocalDateTime time
                && time.isAfter(LocalDateTime.now())));
    }

    private Map<String, Object> persistedFailure() {
        var update = ArgumentCaptor.<LambdaUpdateWrapper<CollectionSyncConflictEntity>>captor();
        verify(items).update(isNull(), update.capture());
        return update.getValue().getParamNameValuePairs();
    }

    @Test void terminalErrorCodesAreRecognisedAsPermanent() {
        assertTrue(CollectionSyncFailurePolicy.isPermanentErrorCode(CollectionSyncFailurePolicy.SUBJECT_GONE));
        assertTrue(CollectionSyncFailurePolicy.isPermanentErrorCode(CollectionSyncFailurePolicy.RETRY_EXHAUSTED));
        assertFalse(CollectionSyncFailurePolicy.isPermanentErrorCode(CollectionSyncFailurePolicy.RETRY_REQUIRED));
        var done=new CollectionSyncConflictEntity(); done.setStatus(CollectionSyncItemStatus.DONE);
        assertTrue(CollectionSyncFailurePolicy.isTerminal(done));
        var retryable=new CollectionSyncConflictEntity();
        retryable.setStatus(CollectionSyncItemStatus.FAILED);
        retryable.setErrorCode(CollectionSyncFailurePolicy.RETRY_REQUIRED);
        assertFalse(CollectionSyncFailurePolicy.isTerminal(retryable));
    }

    @Test void runnerHasUnambiguousSpringConstructor() {
        try(var context=new AnnotationConfigApplicationContext()) {
            context.registerBean(CollectionSyncTaskMapper.class,() -> taskMapper);
            context.registerBean(CollectionSyncConflictMapper.class,() -> items);
            context.registerBean(UserBgmCollectionMapper.class,() -> collections);
            context.registerBean(CollectionSyncTaskService.class,() -> tasks);
            context.registerBean(CollectionSyncItemExecutor.class,() -> executor);
            context.registerBean(CollectionWriteLock.class,() -> locks);
            context.registerBean(BangumiOAuthExecutor.class,() -> oauth);
            context.registerBean(BangumiClient.class,() -> client);
            context.registerBean(UserBgmCollectionSyncRunner.class);
            context.refresh();
            assertNotNull(context.getBean(UserBgmCollectionSyncRunner.class));
        }
    }
}
