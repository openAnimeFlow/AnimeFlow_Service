package com.ligg.flowclient.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ligg.api.bangumiapi.BangumiClient;
import tools.jackson.databind.ObjectMapper;
import com.ligg.common.entity.CollectionSyncConflictEntity;
import com.ligg.common.entity.UserOauthEntity;
import com.ligg.common.statuenum.CollectionSyncItemStatus;
import com.ligg.common.statuenum.CollectionRemoteSyncStatus;
import com.ligg.common.statuenum.BgmCollectionSyncStatus;
import com.ligg.common.statuenum.CollectionSyncPhase;
import com.ligg.common.statuenum.CollectionSyncTaskErrorCode;
import com.ligg.common.thirdparty.bangumi.response.UserCollectionsDto;
import com.ligg.flowclient.mapper.BangumiSubjectMapper;
import com.ligg.flowclient.mapper.UserBgmCollectionMapper;
import com.ligg.flowclient.module.dto.UpdateUserCollectionDto;
import com.ligg.flowclient.module.enums.CollectionSort;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Creates and drops an isolated database; never reads or changes application rows. */
@EnabledIfEnvironmentVariable(named = "COLLECTION_TEST_MYSQL_URL", matches = ".+")
class CollectionPersistenceMySqlTest {
    private DriverManagerDataSource admin;
    private DriverManagerDataSource dataSource;
    private AnnotationConfigApplicationContext context;
    private String database;
    private UserBgmCollectionMapper mapper;
    private LocalCollectionWriter writer;

    @Configuration
    @EnableTransactionManagement
    static class Transactions {}

    @BeforeEach
    void setup() throws Exception {
        admin = new DriverManagerDataSource(System.getenv("COLLECTION_TEST_MYSQL_URL"),
                System.getenv("COLLECTION_TEST_MYSQL_USER"), System.getenv("COLLECTION_TEST_MYSQL_PASSWORD"));
        database = "anime_flow_p1_test_" + UUID.randomUUID().toString().replace("-", "");
        new JdbcTemplate(admin).execute("CREATE DATABASE " + database);
        String url = System.getenv("COLLECTION_TEST_MYSQL_URL");
        int query = url.indexOf('?');
        String urlWithoutOptions = query < 0 ? url : url.substring(0, query);
        int schemeEnd = urlWithoutOptions.indexOf("://");
        int databaseSeparator = urlWithoutOptions.indexOf('/', schemeEnd < 0 ? 0 : schemeEnd + 3);
        String base = databaseSeparator < 0
                ? urlWithoutOptions
                : urlWithoutOptions.substring(0, databaseSeparator);
        String options = query < 0 ? "" : url.substring(query);
        dataSource = new DriverManagerDataSource(base + "/" + database + options,
                System.getenv("COLLECTION_TEST_MYSQL_USER"), System.getenv("COLLECTION_TEST_MYSQL_PASSWORD"));
        Path schema = Path.of("../db/anime_flow.sql");
        if (!schema.toFile().exists()) schema = Path.of("db/anime_flow.sql");
        new ResourceDatabasePopulator(new FileSystemResource(schema)).execute(dataSource);
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_bgm_collection(user_id, subject_id, bgm_interest_id, type, comment, bgm_updated_at, is_private, `private`, local_updated_at) VALUES (8, 41, 123, 2, '', 100, 1, 0, CURRENT_TIMESTAMP(3))");
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(UserBgmCollectionMapper.class);
        config.addMapper(BangumiSubjectMapper.class);
        config.addMapper(com.ligg.flowclient.mapper.CollectionSyncTaskMapper.class);
        config.addMapper(com.ligg.flowclient.mapper.CollectionSyncConflictMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(config);
        factory.setMapperLocations(
                new ClassPathResource("mapper/UserBgmCollectionMapper.xml"),
                new ClassPathResource("mapper/CollectionSyncTaskMapper.xml"),
                new ClassPathResource("mapper/CollectionSyncConflictMapper.xml"));
        var template = new SqlSessionTemplate(factory.getObject());
        mapper = template.getMapper(UserBgmCollectionMapper.class);
        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(dataSource));
        context.registerBean(UserBgmCollectionMapper.class, () -> mapper);
        context.registerBean(BangumiSubjectMapper.class, () -> template.getMapper(BangumiSubjectMapper.class));
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.registerBean(LocalCollectionWriter.class);
        context.refresh();
        writer = context.getBean(LocalCollectionWriter.class);
        syncTasks = template.getMapper(com.ligg.flowclient.mapper.CollectionSyncTaskMapper.class);
        syncItems = template.getMapper(com.ligg.flowclient.mapper.CollectionSyncConflictMapper.class);
    }

    private com.ligg.flowclient.mapper.CollectionSyncTaskMapper syncTasks;
    private com.ligg.flowclient.mapper.CollectionSyncConflictMapper syncItems;

    @Test
    void terminalFailedTaskDoesNotBlockEditingButActiveConflictDoes() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_bgm_collection_sync_task(id,user_id,subject_type,request_id,status,phase) VALUES(101,10,2,'failed','FAILED','APPLYING')");
        jdbc.update("""
                INSERT INTO user_bgm_collection_sync_item(task_id,user_id,subject_id,subject_type,status,error_code)
                VALUES (101,10,42,2,'CONFLICT',NULL),
                       (101,10,43,2,'RESOLUTION_PENDING',NULL),
                       (101,10,44,2,'APPLY_PENDING',NULL),
                       (101,10,45,2,'FAILED','ITEM_RETRY_REQUIRED'),
                       (101,10,46,2,'FAILED','BANGUMI_COMMENT_UNSUPPORTED')
                """);
        for (int subjectId : List.of(42, 43, 44, 45, 46)) {
            assertEquals(0, mapper.countBlockedSyncItems(10L, subjectId), "subjectId=" + subjectId);
        }
        jdbc.update("INSERT INTO user_bgm_collection_sync_task(id,user_id,subject_type,request_id,status,phase) VALUES(102,10,2,'active','WAITING_CONFLICT','RESOLVING')");
        jdbc.update("INSERT INTO user_bgm_collection_sync_item(task_id,user_id,subject_id,subject_type,status) VALUES(102,10,42,2,'CONFLICT')");
        assertEquals(1, mapper.countBlockedSyncItems(10L, 42));
    }

    @Test
    @SuppressWarnings("unchecked")
    void scanRetriesOnceAcrossWorkerRestartThenAllowsANewTask() {
        var binding = new UserOauthEntity();
        binding.setId(50L);
        binding.setPlatformUid(60L);
        binding.setAccessToken("test");
        var tokens = mock(BangumiOAuthTokenService.class);
        when(tokens.requireBangumiOauth(10L)).thenReturn(binding);
        when(tokens.findBangumiOauth(10L)).thenReturn(binding);
        var oauth = mock(BangumiOAuthExecutor.class);
        when(oauth.execute(eq(binding), any())).thenAnswer(invocation ->
                ((java.util.function.Function<String, ?>) invocation.getArgument(1)).apply("test"));
        var client = mock(BangumiClient.class);
        var anime = new UserCollectionsDto.Item();
        anime.setId(42);
        anime.setType(2);
        var firstPage = new UserCollectionsDto();
        firstPage.setTotal(1);
        firstPage.setData(List.of(anime));
        var changed = new UserCollectionsDto.Item();
        changed.setId(42);
        changed.setType(2);
        changed.setName("updated");
        var changedPage = new UserCollectionsDto();
        changedPage.setTotal(1);
        changedPage.setData(List.of(changed));
        var empty = new UserCollectionsDto();
        empty.setTotal(0);
        empty.setData(List.of());
        when(client.getMeCollections("test", 2, 1, 50, 0)).thenReturn(firstPage, empty);
        when(client.getMeCollections("test", 2, 2, 50, 0)).thenReturn(changedPage, empty);
        when(client.getMeCollections("test", 2, 3, 50, 0)).thenThrow(new IllegalStateException("invalid page"));
        var lock = new CollectionWriteLock(dataSource);
        var tasks = new CollectionSyncTaskService(syncTasks, syncItems, lock, tokens, mock(CollectionSyncEvents.class));
        var executor = mock(CollectionSyncItemExecutor.class);
        when(executor.scanSnapshot(anime)).thenReturn("{\"id\":42,\"type\":2}");
        when(executor.scanSnapshot(changed)).thenReturn("{\"id\":42,\"type\":2,\"name\":\"updated\"}");
        var task = tasks.createOrGet(10L, 2, "first-scan");
        var runner = new UserBgmCollectionSyncRunner(syncTasks, syncItems, mapper, tasks, executor, lock, oauth, client);

        runner.runTask(task.getId());
        var waiting = syncTasks.selectById(task.getId());
        assertEquals(BgmCollectionSyncStatus.PARTIAL_FAILED, waiting.getStatus());
        assertEquals(CollectionSyncTaskErrorCode.SYNC_RETRY_REQUIRED, waiting.getErrorCode());
        assertEquals(1, tasks.toStatus(waiting).getScannedCount());
        assertTrue(syncItems.selectRunnable(task.getId(), LocalDateTime.now()).getFirst().getScanSnapshot().contains("updated"));
        verify(executor, never()).execute(any(), any());
        var jdbc = new JdbcTemplate(dataSource);

        var restarted = new UserBgmCollectionSyncRunner(syncTasks, syncItems, mapper, tasks, executor, lock, oauth, client);
        restarted.recover();
        verify(client, times(1)).getMeCollections("test", 2, 1, 50, 0);
        assertEquals(1, tasks.toStatus(waiting).getScannedCount());
        jdbc.update("UPDATE user_bgm_collection_sync_task SET heartbeat_at = NOW() - INTERVAL 2 MINUTE WHERE id=?", task.getId());
        restarted.recover();

        var failed = syncTasks.selectById(task.getId());
        assertEquals(BgmCollectionSyncStatus.FAILED, failed.getStatus());
        assertNotNull(failed.getFinishedAt());
        assertNull(failed.getErrorCode());
        assertEquals(0, tasks.toStatus(failed).getScannedCount());
        var now = LocalDateTime.now();
        assertTrue(syncTasks.selectRecoverable(now, now.minusMinutes(1)).isEmpty());
        restarted.runTask(task.getId());
        verify(client, times(2)).getMeCollections("test", 2, 1, 50, 0);
        verify(executor, never()).execute(any(), any());
        assertNotEquals(task.getId(), tasks.createOrGet(10L, 2, "next-scan").getId());
    }

    @Test
    void recoveryPicksDueWorkAndTasksThatNeedFinalization() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("""
                INSERT INTO user_bgm_collection_sync_task (id,user_id,subject_type,request_id,status,phase)
                VALUES (101,101,2,'conflict-only','WAITING_CONFLICT','RESOLVING'),
                       (102,102,2,'backoff','PARTIAL_FAILED','APPLYING'),
                       (103,103,2,'conflict-and-retry','WAITING_CONFLICT','RESOLVING'),
                       (104,104,2,'finalize','RUNNING','APPLYING'),
                       (105,105,2,'new-scan','QUEUED','SCANNING'),
                       (106,106,2,'retry-finalize','PARTIAL_FAILED','APPLYING')
                """);
        var now = LocalDateTime.now();
        jdbc.update("""
                INSERT INTO user_bgm_collection_sync_item
                    (task_id,user_id,subject_id,subject_type,status,error_code,next_retry_at)
                VALUES (101,101,41,2,'CONFLICT',NULL,NULL),
                       (102,102,41,2,'FAILED','ITEM_RETRY_REQUIRED',?),
                       (103,103,41,2,'CONFLICT',NULL,NULL),
                       (103,103,42,2,'FAILED','ITEM_RETRY_EXHAUSTED',NULL),
                       (103,103,43,2,'FAILED','ITEM_RETRY_REQUIRED',?),
                       (103,103,44,2,'FAILED',NULL,NULL),
                       (106,106,41,2,'FAILED','ITEM_RETRY_EXHAUSTED',NULL)
                """, now.plusMinutes(2), now.minusMinutes(1));

        assertEquals(List.of(103L, 104L, 105L, 106L), syncTasks.selectRecoverable(now, now.minusMinutes(1))
                .stream().map(task -> task.getId()).toList());
        assertEquals(List.of(43, 44), syncItems.selectRunnable(103L, now)
                .stream().map(CollectionSyncConflictEntity::getSubjectId).toList());

        var binding = new UserOauthEntity();
        binding.setId(50L);
        binding.setPlatformUid(60L);
        binding.setAccessToken("test");
        jdbc.update("UPDATE user_bgm_collection_sync_task SET oauth_id=50,bgm_account_uid=60 WHERE id=106");
        var tokens = mock(BangumiOAuthTokenService.class);
        when(tokens.findBangumiOauth(106L)).thenReturn(binding);
        var lock = new CollectionWriteLock(dataSource);
        var tasks = new CollectionSyncTaskService(syncTasks, syncItems, lock, tokens, mock(CollectionSyncEvents.class));
        tasks.finishPass(syncTasks.selectById(106L));
        var failed = syncTasks.selectById(106L);
        assertEquals(BgmCollectionSyncStatus.FAILED, failed.getStatus());
        assertEquals(1, failed.getFailedCount());
    }

    @Test
    void taskLevelErrorsStopRetryingInApplyingAndResolving() {
        var binding = new UserOauthEntity();
        binding.setId(50L);
        binding.setPlatformUid(60L);
        var tokens = mock(BangumiOAuthTokenService.class);
        when(tokens.findBangumiOauth(anyLong())).thenReturn(binding);
        var lock = new CollectionWriteLock(dataSource);
        var tasks = new CollectionSyncTaskService(syncTasks, syncItems, lock, tokens, mock(CollectionSyncEvents.class));
        var executor = mock(CollectionSyncItemExecutor.class);
        var client = mock(BangumiClient.class);
        var runner = new UserBgmCollectionSyncRunner(syncTasks, syncItems, mapper, tasks, executor, lock,
                mock(BangumiOAuthExecutor.class), client);
        var jdbc = new JdbcTemplate(dataSource);
        for (var phase : List.of(CollectionSyncPhase.APPLYING, CollectionSyncPhase.RESOLVING)) {
            long id = 110L + phase.ordinal();
            jdbc.update("""
                    INSERT INTO user_bgm_collection_sync_task
                        (id,user_id,subject_type,bgm_account_uid,oauth_id,request_id,status,phase,conflict_count)
                    VALUES (?,?,2,60,50,'in-progress','RUNNING',?,1)
                    """, id, id, phase.name());
            runner.runTask(id);
            assertEquals(CollectionSyncTaskErrorCode.SYNC_RETRY_REQUIRED, syncTasks.selectById(id).getErrorCode());
            jdbc.update("UPDATE user_bgm_collection_sync_task SET heartbeat_at = NOW() - INTERVAL 2 MINUTE WHERE id=?", id);
            runner.recover();
            var failed = syncTasks.selectById(id);
            assertEquals(BgmCollectionSyncStatus.FAILED, failed.getStatus());
            assertEquals(0, tasks.toStatus(failed).getPendingConflictCount());
        }
        verifyNoInteractions(executor, client);
    }

    @Test
    void durableTasksEnforceUniquenessAndResolveAfterWorkerRestart() {
        var oauth = new UserOauthEntity(); oauth.setId(50L); oauth.setPlatformUid(60L);
        oauth.setAccessToken("test");
        var tokens = org.mockito.Mockito.mock(BangumiOAuthTokenService.class);
        org.mockito.Mockito.when(tokens.requireBangumiOauth(10L)).thenReturn(oauth);
        org.mockito.Mockito.when(tokens.findBangumiOauth(10L)).thenReturn(oauth);
        var lock = new CollectionWriteLock(dataSource);
        var tasks = new CollectionSyncTaskService(syncTasks,syncItems,lock,tokens, org.mockito.Mockito.mock(CollectionSyncEvents.class));
        var task = tasks.createOrGet(10L,2,"request-1");
        assertEquals(task.getId(),tasks.createOrGet(10L,2,"request-2").getId());
        var jdbc = new JdbcTemplate(dataSource);
        assertThrows(org.springframework.dao.DuplicateKeyException.class,() ->
                jdbc.update("INSERT INTO user_bgm_collection_sync_task(user_id,subject_type,request_id,status,phase) VALUES(10,2,'other','QUEUED','SCANNING')"));
        var dto = new UpdateUserCollectionDto(); dto.setSubjectType(2); dto.setType(3);
        dto.setComment("pending comment");
        lock.execute(10L,42,() -> writer.save(10L,42,dto,null));
        var item = new CollectionSyncConflictEntity();
        item.setUserId(10L); item.setTaskId(task.getId()); item.setSubjectId(42); item.setSubjectType(2);
        item.setStatus(CollectionSyncItemStatus.PLANNED); item.setConflictVersion(0L);
        var remote = new com.ligg.common.thirdparty.bangumi.response.SubjectDetailDto();
        remote.setId(42); remote.setType(2);
        remote.setInterest(new com.ligg.common.thirdparty.bangumi.response.SubjectDetailDto.SubjectInterest());
        remote.getInterest().setId(12345L); remote.getInterest().setType(2);
        item.setScanSnapshot(writer.writeJson(remote));
        syncItems.insert(item);
        item = syncItems.selectById(item.getId()); // A fresh worker reads the persisted pagination snapshot.
        assertNotNull(item.getScanSnapshot());
        var client = org.mockito.Mockito.mock(com.ligg.api.bangumiapi.BangumiClient.class);
        org.mockito.Mockito.when(client.getSubject(42,"test")).thenAnswer(i -> remote);
        var oauthExecutor = org.mockito.Mockito.mock(BangumiOAuthExecutor.class);
        org.mockito.Mockito.when(oauthExecutor.execute(org.mockito.ArgumentMatchers.any(UserOauthEntity.class),
                org.mockito.ArgumentMatchers.<java.util.function.Function<String,Object>>any()))
                .thenAnswer(i -> ((java.util.function.Function<String,?>)i.getArgument(1)).apply("test"));
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
                new DataSourceTransactionManager(dataSource));
        var worker = new CollectionSyncItemExecutor(tasks,syncTasks,syncItems,mapper,writer,lock,
                oauthExecutor,client,new ObjectMapper(),transaction);
        worker.execute(task,item);
        org.mockito.Mockito.verifyNoInteractions(client);
        item = syncItems.selectById(item.getId());
        assertEquals(CollectionSyncItemStatus.CONFLICT,item.getStatus());
        assertEquals(CollectionRemoteSyncStatus.CONFLICT,writer.find(10L,42).getRemoteSyncStatus());
        // Ordinary edits retain the guard and their dirty fields.
        dto.setRate(8);
        lock.execute(10L,42,() -> writer.save(10L,42,dto,oauth));
        assertEquals(CollectionRemoteSyncStatus.CONFLICT,writer.find(10L,42).getRemoteSyncStatus());
        final long conflictId=item.getId(), oldVersion=item.getConflictVersion();
        assertThrows(IllegalArgumentException.class,() -> worker.resolve(10L,task.getId(),conflictId,oldVersion,5));
        item=syncItems.selectById(conflictId);
        assertTrue(item.getConflictVersion()>oldVersion);
        long acceptedVersion=item.getConflictVersion();
        worker.resolve(10L,task.getId(),conflictId,acceptedVersion,5);
        assertEquals(3,writer.find(10L,42).getType());
        // Simulate a fresh process using only persisted task/item state.
        var restarted = new CollectionSyncItemExecutor(tasks,syncTasks,syncItems,mapper,writer,lock,
                oauthExecutor,client,new ObjectMapper(),transaction);
        org.mockito.Mockito.doAnswer(i -> {
            var payload=(com.ligg.common.thirdparty.bangumi.request.UpdateCollectionBody)i.getArgument(2);
            remote.getInterest().setType(payload.getType()); remote.getInterest().setRate(payload.getRate());
            remote.getInterest().setComment(payload.getComment()); remote.getInterest().setTags(payload.getTags());
            return null;
        }).when(client).updateCollection(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.eq(42),
                org.mockito.ArgumentMatchers.any());
        var failingItems = org.mockito.Mockito.spy(syncItems);
        org.mockito.Mockito.doAnswer(invocation -> {
            var update = (com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<?>) invocation.getArgument(1);
            if (update.getParamNameValuePairs().values().stream()
                    .anyMatch(value -> "DONE".equals(String.valueOf(value))))
                throw new IllegalStateException("simulated crash before item confirmation");
            return syncItems.update(null, invocation.getArgument(1));
        }).when(failingItems).update(org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.any(com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class));
        var interrupted = new CollectionSyncItemExecutor(tasks,syncTasks,failingItems,mapper,writer,lock,
                oauthExecutor,client,new ObjectMapper(),transaction);
        assertThrows(IllegalStateException.class,() -> interrupted.execute(task,syncItems.selectById(conflictId)));
        assertEquals(3,writer.find(10L,42).getType()); // local completion rolls back with item completion
        assertEquals(CollectionSyncItemStatus.APPLY_PENDING,syncItems.selectById(conflictId).getStatus());
        assertEquals(5,remote.getInterest().getType()); // external write already happened
        restarted.execute(task,syncItems.selectById(conflictId)); // confirm, do not repeat PUT
        assertEquals(CollectionSyncItemStatus.DONE,syncItems.selectById(conflictId).getStatus());
        assertEquals(5,writer.find(10L,42).getType());
        assertEquals(8,writer.find(10L,42).getRate());
        assertEquals("pending comment",writer.find(10L,42).getComment());
        assertNull(writer.find(10L,42).getPendingPayload());
        tasks.summarize(task);
        assertEquals(BgmCollectionSyncStatus.SUCCESS, syncTasks.selectById(task.getId()).getStatus());
        assertEquals(1,syncTasks.selectById(task.getId()).getResolvedCount());
        assertEquals(task.getId(),tasks.createOrGet(10L,2,"request-1").getId());
        restarted.resolve(10L,task.getId(),conflictId,acceptedVersion,5);
        org.mockito.Mockito.verify(client,org.mockito.Mockito.times(1)).updateCollection(
                org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyInt(),org.mockito.ArgumentMatchers.any());
    }

    @AfterEach
    void cleanup() {
        if (context != null) context.close();
        if (database != null) new JdbcTemplate(admin).execute("DROP DATABASE " + database);
    }

    @Test
    void migrationLocalSaveClearAndRestartRecoveryUseRealMapper() {
        var dto = new UpdateUserCollectionDto(); dto.setType(1); dto.setSubjectType(2);
        var lock = new CollectionWriteLock(dataSource);
        var row = lock.execute(10L, 42, () -> writer.save(10L, 42, dto, null));
        assertNull(row.getBgmInterestId());
        assertEquals(List.of(), mapper.selectUserSubjectInterest(10L, 42).getTags());
        assertEquals(2, new JdbcTemplate(dataSource).queryForObject("SELECT COUNT(*) FROM user_bgm_collection", Integer.class));
        assertTrue(mapper.selectUserSubjectInterest(8L, 41).getPrivately());
        assertNotNull(mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0).get(0).getLocalUpdatedAt());
        var oauth = new UserOauthEntity(); oauth.setId(5L); oauth.setPlatformUid(6L);
        dto.setTags(List.of()); dto.setComment("");
        lock.execute(10L, 42, () -> writer.save(10L, 42, dto, oauth));
        new JdbcTemplate(dataSource).update("UPDATE user_bgm_collection SET next_retry_at=CURRENT_TIMESTAMP WHERE user_id=10");
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("INSERT INTO user_bgm_collection_sync_task(user_id, subject_type, request_id, status, phase) VALUES (10, 2, 'blocking-upload-test', 'RUNNING', 'APPLYING')");
        assertTrue(mapper.selectPendingUploads().isEmpty());
        jdbc.update("UPDATE user_bgm_collection_sync_task SET status='SUCCESS', finished_at=CURRENT_TIMESTAMP WHERE user_id=10 AND request_id='blocking-upload-test'");
        var persisted = mapper.selectPendingUploads().get(0);
        assertEquals(CollectionRemoteSyncStatus.PENDING, persisted.getRemoteSyncStatus());
        assertEquals(2L, persisted.getVersion());
        assertEquals(List.of(), writer.readPayload(persisted.getPendingPayload()).getTags());
        persisted.setPendingPayload(null); persisted.setRemoteBaseline(null); persisted.setNextRetryAt(null);
        persisted.setRemoteSyncStatus(CollectionRemoteSyncStatus.SYNCED);
        assertEquals(1, mapper.updateRemoteState(persisted));
        assertNull(writer.find(10L, 42).getPendingPayload());
        assertTrue(mapper.selectPendingUploads().isEmpty());
        persisted.setVersion(1L);
        assertEquals(0, mapper.updateRemoteState(persisted));
    }

    @Test
    void watchSortUsesPlayHistoryAndKeepsCollectionsWithoutHistoryAndPagination() {
        var jdbc = new JdbcTemplate(dataSource);
        jdbc.update("UPDATE user_bgm_collection SET local_updated_at='2026-01-01' WHERE user_id=8");
        jdbc.update("INSERT INTO user_bgm_collection(user_id, subject_id, type, comment, bgm_updated_at, local_updated_at) VALUES "
                + "(8, 42, 2, '', 100, '2026-01-03'),"
                + "(8, 43, 2, '', 100, '2026-01-02'),"
                + "(8, 44, 2, '', 100, '2026-01-04')");
        jdbc.update("INSERT INTO user_play_history(user_id, subject_id, episode_id, last_played_at, is_completed) VALUES "
                + "(8, 41, 9102, '2026-02-03', 0),"
                + "(8, 42, 9103, '2026-02-02', 1),"
                + "(9, 42, 9103, '2026-02-11', 0),"
                + "(8, 43, 9105, '2026-02-02', 0),"
                + "(9, 44, 9106, '2026-02-12', 0)");
        // 标记已看的时间不参与播放历史排序。
        jdbc.update("INSERT INTO user_episode_watch(user_id, subject_id, episode_id, watch_status, watched_at) VALUES "
                + "(8, 44, 9106, 1, '2026-02-20')");

        assertEquals(List.of(44, 42, 43, 41), mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0)
                .stream().map(row -> row.getSubjectId()).toList());
        assertEquals(List.of(41, 42, 43, 44), mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.WATCH, 20, 0)
                .stream().map(row -> row.getSubjectId()).toList());
        assertEquals(List.of(42, 43), mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.WATCH, 2, 1)
                .stream().map(row -> row.getSubjectId()).toList());
        assertEquals(4, mapper.countByUserFilter(8L, 2, 2, null));

        jdbc.update("UPDATE user_play_history SET last_played_at='2026-02-04' WHERE user_id=8 AND subject_id=42");
        assertEquals(List.of(42, 41, 43, 44), mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.WATCH, 20, 0)
                .stream().map(row -> row.getSubjectId()).toList());
    }

    @Test
    void pageProgressUsesSeasonPositionForContinuingEpisodeNumbers() {
        var jdbc = new JdbcTemplate(dataSource);
        for (int index = 0; index < 11; index++) {
            jdbc.update("INSERT INTO bangumi_episode(id, subject_id, sort, type) VALUES (?, 41, ?, 0)",
                    9100 + index, 25 + index);
        }
        jdbc.update("INSERT INTO bangumi_episode(id, subject_id, sort, type) VALUES "
                + "(9200, 41, 29, 0), (9201, 41, 100, 1)");
        jdbc.update("INSERT INTO user_episode_watch(user_id, subject_id, episode_id, watch_status) VALUES "
                + "(8, 41, 9201, 1), (9, 41, 9110, 1), (8, 41, 9109, 0)");

        var unwatched = mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0).get(0);
        assertEquals(11, unwatched.getTotalEpisodes());
        assertEquals(0, unwatched.getWatchedEpisode());
        assertNull(unwatched.getNextEpisodeSort());
        assertNull(unwatched.getNextEpisodeAirDate());

        String today = java.time.LocalDate.now().toString();
        String later = java.time.LocalDate.now().plusDays(3).toString();
        // 连续编号 30 对应本季第 6 集；同日播出按集号选择，并忽略特别篇。
        jdbc.update("UPDATE bangumi_episode SET airdate=? WHERE id IN (9105, 9106, 9201)", today);
        jdbc.update("UPDATE bangumi_episode SET airdate=? WHERE id=9100", later);

        jdbc.update("INSERT INTO user_episode_watch(user_id, subject_id, episode_id, watch_status) VALUES "
                + "(8, 41, 9104, 1), (8, 41, 9105, 1), (8, 41, 9200, 1)");
        for (var sort : CollectionSort.values()) {
            var row = mapper.selectPageByUserFilter(8L, 2, 2, null, sort, 20, 0).get(0);
            assertEquals(11, row.getTotalEpisodes());
            assertEquals(6, row.getWatchedEpisode()); // 编号 30 是本季第 6 集，不要求前 5 集全看过。
            assertEquals(6, row.getNextEpisodeSort());
            assertEquals(today, row.getNextEpisodeAirDate());
        }

        jdbc.update("UPDATE user_bgm_collection SET ep_status=4 WHERE user_id=8 AND subject_id=41");
        assertEquals(6, mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0)
                .get(0).getWatchedEpisode());
        jdbc.update("UPDATE user_bgm_collection SET ep_status=8 WHERE user_id=8 AND subject_id=41");
        assertEquals(8, mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0)
                .get(0).getWatchedEpisode());
    }

    @Test
    void pageRowCarriesEpisodeTotalWatchProgressAndNextAirDate() {
        var jdbc = new JdbcTemplate(dataSource);
        String future = java.time.LocalDate.now().plusDays(3).toString();
        jdbc.update("INSERT INTO bangumi_episode(id, airdate, subject_id, sort, type) VALUES "
                + "(9001, '2020-01-01', 41, 1, 0),"
                + "(9002, '2020-01-08', 41, 2, 0),"
                + "(9003, ?, 41, 3, 0),"
                + "(9004, '2020-01-22', 41, 3, 0),"
                + "(9005, '2020-01-05', 41, 1, 1),"
                + "(9006, '2005年10月1日', 41, 4, 0)", future);
        jdbc.update("INSERT INTO user_episode_watch(user_id, subject_id, episode_id, watch_status) VALUES "
                + "(8, 41, 9002, 1), (8, 41, 9005, 0)");

        var row = mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0).get(0);

        assertEquals(4, row.getTotalEpisodes()); // 正片 sort 1/2/3/4 去重，重复归档行与特别篇不计入
        assertEquals(2, row.getWatchedEpisode()); // 本地逐集记录看到第 2 集
        assertEquals(future, row.getNextEpisodeAirDate()); // 非 ISO 的播出日期不参与比较
        assertEquals(3, row.getNextEpisodeSort());

        jdbc.update("UPDATE user_bgm_collection SET ep_status = 3 WHERE user_id = 8 AND subject_id = 41");

        var synced = mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0).get(0);
        assertEquals(3, synced.getWatchedEpisode()); // 同步进度更靠前时取两者较大值

        jdbc.update("UPDATE user_bgm_collection SET ep_status = 9 WHERE user_id = 8 AND subject_id = 41");

        var ahead = mapper.selectPageByUserFilter(8L, 2, 2, null, CollectionSort.DEFAULT, 20, 0).get(0);
        assertEquals(9, ahead.getWatchedEpisode()); // 超出正片集数时由服务层封顶，mapper 返回原始值
    }

    @Test
    void separateConnectionsCannotOverlapAndExceptionsReleaseLock() {
        var first = new CollectionWriteLock(dataSource);
        var second = new CollectionWriteLock(dataSource);
        assertThrows(IllegalArgumentException.class, () -> first.execute(10L, 42, () -> {
            assertThrows(IllegalStateException.class, () -> second.execute(10L, 42, () -> "blocked"));
            throw new IllegalArgumentException("interrupted operation");
        }));
        assertEquals("released", second.execute(10L, 42, () -> "released"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void uploadRunsAfterCommitAndANewWorkerRecoversPersistedFailure() {
        var tokens = org.mockito.Mockito.mock(BangumiOAuthTokenService.class);
        var executor = org.mockito.Mockito.mock(BangumiOAuthExecutor.class);
        var client = org.mockito.Mockito.mock(com.ligg.api.bangumiapi.BangumiClient.class);
        var oauth = new UserOauthEntity(); oauth.setId(5L); oauth.setPlatformUid(6L);
        oauth.setAccessToken("test");
        org.mockito.Mockito.when(tokens.findBangumiOauth(10L)).thenReturn(oauth);
        org.mockito.Mockito.when(executor.execute(org.mockito.ArgumentMatchers.any(UserOauthEntity.class),
                        org.mockito.ArgumentMatchers.any(java.util.function.Function.class)))
                .thenAnswer(invocation -> ((java.util.function.Function<String, ?>) invocation.getArgument(1)).apply("test"));
        org.mockito.Mockito.when(client.getSubject(42, "test")).thenAnswer(invocation -> {
            assertFalse(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            assertEquals(1, new JdbcTemplate(dataSource).queryForObject(
                    "SELECT COUNT(*) FROM user_bgm_collection WHERE user_id=10", Integer.class));
            throw new IllegalStateException("temporary network failure");
        });
        var lock = new CollectionWriteLock(dataSource);
        var upload = new CollectionUploadService(writer, mapper, lock, tokens, executor, client, new ObjectMapper());
        var service = new com.ligg.flowclient.service.impl.UserBgmCollectionServiceImpl(mapper,
                new ObjectMapper(), lock, writer, upload, tokens, org.mockito.Mockito.mock(ImageBackfillService.class),
                org.mockito.Mockito.mock(com.ligg.flowclient.service.CollectionSyncTaskService.class));
        var dto = new UpdateUserCollectionDto(); dto.setType(3); dto.setSubjectType(2);
        dto.setComment("hello \uD83D\uDE05");
        assertEquals(com.ligg.common.statuenum.CollectionRemoteSyncStatus.PENDING,
                service.updateCollection(10L, 42, dto).remoteSyncStatus());
        var persisted = writer.find(10L, 42);
        assertNotNull(persisted.getPendingPayload());
        assertEquals(CollectionRemoteSyncStatus.PENDING, persisted.getRemoteSyncStatus());
        new JdbcTemplate(dataSource).update("UPDATE user_bgm_collection SET next_retry_at=CURRENT_TIMESTAMP WHERE user_id=10");
        org.mockito.Mockito.reset(client);
        var detail = new com.ligg.common.thirdparty.bangumi.response.SubjectDetailDto();
        var interest = new com.ligg.common.thirdparty.bangumi.response.SubjectDetailDto.SubjectInterest();
        interest.setId(456L); interest.setType(3); interest.setUpdatedAt(100L); detail.setInterest(interest);
        interest.setComment("hello ?");
        org.mockito.Mockito.when(client.getSubject(42, "test")).thenReturn(detail);
        var restarted = new CollectionUploadService(writer, mapper, lock, tokens, executor, client, new ObjectMapper());
        restarted.retryPending();
        var synced = writer.find(10L, 42);
        assertEquals(CollectionRemoteSyncStatus.SYNCED, synced.getRemoteSyncStatus());
        assertEquals("hello ?", synced.getComment());
        assertNull(synced.getPendingPayload());
        org.mockito.Mockito.verify(client, org.mockito.Mockito.never()).updateCollection(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.any());
    }
}
