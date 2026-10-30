package com.ligg.flowclient.service.impl;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ligg.common.model.CoverImages;
import com.ligg.common.thirdparty.bangumi.model.BangumiSubject;
import com.ligg.common.thirdparty.bangumi.request.SearchSubjectsBody;
import com.ligg.common.thirdparty.bangumi.request.SearchSubjectsFilter;
import com.ligg.common.thirdparty.bangumi.response.SubjectsDto;
import com.ligg.flowclient.mapper.BangumiEpisodeMapper;
import com.ligg.flowclient.mapper.BangumiSubjectMapper;
import com.ligg.flowclient.mapper.UserBgmCollectionMapper;
import com.ligg.flowclient.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Uses an isolated database so the real ngram index and mapper SQL are exercised. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "BANGUMI_SEARCH_TEST_MYSQL_URL", matches = ".+")
class BangumiSearchMySqlTest {
    private JdbcTemplate admin;
    private String database;
    private BangumiServiceImpl service;

    @BeforeAll
    void setup() throws Exception {
        String url = System.getenv("BANGUMI_SEARCH_TEST_MYSQL_URL");
        String username = System.getenv("BANGUMI_SEARCH_TEST_MYSQL_USER");
        String password = System.getenv("BANGUMI_SEARCH_TEST_MYSQL_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        database = "anime_flow_search_test_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + database);
        int query = url.indexOf('?');
        String base = query < 0 ? url : url.substring(0, query);
        int separator = base.indexOf('/', base.indexOf("://") + 3);
        if (separator >= 0) base = base.substring(0, separator);
        String options = query < 0 ? "" : url.substring(query);
        var dataSource = new DriverManagerDataSource(base + "/" + database + options, username, password);
        Path schema = Path.of("../db/anime_flow.sql");
        if (!schema.toFile().exists()) schema = Path.of("db/anime_flow.sql");
        new ResourceDatabasePopulator(new FileSystemResource(schema)).execute(dataSource);
        var jdbc = new JdbcTemplate(dataSource);

        addSubject(jdbc, 1, 2, false, "ジョジョの奇妙な冒険", "JOJO的奇妙冒险", "JOJO", "热血 冒险");
        addSubject(jdbc, 2, 2, false, "スターダストクルセイダース", "JOJO 的 奇妙冒险：星尘斗士", "", "冒险");
        addSubject(jdbc, 3, 2, false, "ダイヤモンドは砕けない", "不灭钻石", "JOJO的奇妙冒险 不灭钻石", "冒险");
        addSubject(jdbc, 4, 2, false, "喜羊羊与灰太狼之破界山海诀", "喜羊羊与灰太狼之破界山海诀", "", "奇幻 冒险");
        addSubject(jdbc, 5, 2, false, "奇妙的冒险", "奇妙的冒险", "", "冒险");
        addSubject(jdbc, 6, 2, false, "JOJO的奇妙冒险 黄金之风", "黄金之风", "", "冒险");
        addSubject(jdbc, 7, 2, true, "", "JOJO的奇妙冒险 成人条目", "", "冒险");
        addSubject(jdbc, 8, 1, false, "", "JOJO的奇妙冒险 漫画", "", "冒险");
        addSubject(jdbc, 9, 2, false, "其他作品", "其他作品", "", "JOJO的奇妙冒险 冒险");

        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(BangumiSubjectMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(config);
        factory.setMapperLocations(new ClassPathResource("mapper/BangumiSubjectMapper.xml"));
        @SuppressWarnings("resource")
        var template = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        var mapper = template.getMapper(BangumiSubjectMapper.class);
        var images = mock(ImageBackfillService.class);
        when(images.resolve(any(), anyInt(), any())).thenReturn(new CoverImages());
        service = new BangumiServiceImpl(mock(BangumiEpisodeMapper.class), mapper, new ObjectMapper(),
                images, mock(UserBgmCollectionMapper.class), mock(UserEpisodeWatchService.class),
                mock(EpisodeCoverBackfillService.class), mock(BangumiOAuthTokenService.class),
                mock(com.ligg.api.bangumiapi.BangumiClient.class));
    }

    @AfterAll
    void cleanup() {
        if (admin != null && database != null) admin.execute("DROP DATABASE IF EXISTS " + database);
    }

    @Test
    void fullTitleExcludesPartialTitlesAndTagOnlyMatches() {
        SubjectsDto result = service.searchSubjects(body("jojo的奇妙冒险"), 20, 0, null, true);
        assertEquals(4, result.getTotal());
        assertEquals(Set.of(1, 2, 3, 6), ids(result));
        assertEquals(1, result.getData().getFirst().getId());
    }

    @Test
    void preservesCompactTitlesAndAliasSearch() {
        assertEquals(Set.of(1, 2, 3, 6), ids(service.searchSubjects(body(" JOJO 的 奇妙冒险 "), 20, 0, null, true)));
        assertEquals(Set.of(1, 2, 3, 6), ids(service.searchSubjects(body("jojo"), 20, 0, null, true)));
    }

    @Test
    void preservesSeasonTitleFallback() {
        SubjectsDto result = service.searchSubjects(body("jojo的奇妙冒险第二季"), 20, 0, null, true);
        assertEquals(4, result.getTotal());
        assertEquals(Set.of(1, 2, 3, 6), ids(result));
    }

    @Test
    void paginationUsesTheSameMatchingRulesAsTotal() {
        SearchSubjectsBody body = body("jojo的奇妙冒险");
        SubjectsDto first = service.searchSubjects(body, 2, 0, null, true);
        SubjectsDto second = service.searchSubjects(body, 2, 2, null, true);
        assertEquals(4, first.getTotal());
        assertEquals(4, second.getTotal());
        assertEquals(2, first.getData().size());
        assertEquals(2, second.getData().size());
        Set<Integer> combined = ids(first);
        combined.addAll(ids(second));
        assertEquals(Set.of(1, 2, 3, 6), combined);
        SubjectsDto beyond = service.searchSubjects(body, 2, 4, null, true);
        assertEquals(4, beyond.getTotal());
        assertTrue(beyond.getData().isEmpty());
    }

    @Test
    void keepsExplicitTagAndTypeFilters() {
        SearchSubjectsBody body = body("jojo的奇妙冒险");
        var filter = new SearchSubjectsFilter();
        filter.setTags(List.of("热血"));
        body.setFilter(filter);
        SubjectsDto tagged = service.searchSubjects(body, 20, 0, null, true);
        assertEquals(1, tagged.getTotal());
        assertEquals(Set.of(1), ids(tagged));
        filter.setTags(null);
        filter.setType(List.of(1));
        SubjectsDto manga = service.searchSubjects(body, 20, 0, null, true);
        assertEquals(1, manga.getTotal());
        assertEquals(Set.of(8), ids(manga));
    }

    @Test
    void preservesExactSubjectIdAndEmptyResults() {
        assertEquals(Set.of(4), ids(service.searchSubjects(body("4"), 20, 0, null, true)));
        SubjectsDto result = service.searchSubjects(body("完全不存在的作品名称"), 20, 0, null, true);
        assertEquals(0, result.getTotal());
        assertTrue(result.getData().isEmpty());
    }

    private static SearchSubjectsBody body(String keyword) {
        var body = new SearchSubjectsBody();
        body.setKeyword(keyword);
        return body;
    }

    private static Set<Integer> ids(SubjectsDto result) {
        return result.getData().stream().map(BangumiSubject::getId).collect(Collectors.toSet());
    }

    private static void addSubject(JdbcTemplate jdbc, int id, int type, boolean nsfw,
                                   String name, String nameCn, String aliases, String tags) {
        jdbc.update("INSERT INTO bangumi_subject(id, type, nsfw, name, name_cn) VALUES (?, ?, ?, ?, ?)",
                id, type, nsfw, name, nameCn);
        jdbc.update("""
                INSERT INTO bangumi_subject_search(subject_id, type, nsfw, name, name_cn,
                    aliases, tags_text, meta_tags_text, search_text)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'TV 日本', ?)
                """, id, type, nsfw, name, nameCn, aliases, tags,
                String.join(" ", name, nameCn, aliases, tags));
    }
}
