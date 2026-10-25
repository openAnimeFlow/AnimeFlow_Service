package com.ligg.flowclient.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.spring.MybatisSqlSessionFactoryBean;
import com.ligg.common.response.PageResponse;
import com.ligg.common.vo.bangumi.SubjectWallpapersVo;
import com.ligg.flowclient.mapper.BangumiSubjectBackdropCacheMapper;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the real mapper against fixture tables in a temporary, isolated MySQL database. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@EnabledIfEnvironmentVariable(named = "WALLPAPER_TEST_MYSQL_URL", matches = ".+")
class WallpaperRecommendationsMySqlTest {
    private JdbcTemplate admin;
    private JdbcTemplate jdbc;
    private String database;
    private SubjectWallpaperService service;

    @BeforeAll
    void setup() throws Exception {
        String url = System.getenv("WALLPAPER_TEST_MYSQL_URL");
        String username = System.getenv("WALLPAPER_TEST_MYSQL_USER");
        String password = System.getenv("WALLPAPER_TEST_MYSQL_PASSWORD");
        admin = new JdbcTemplate(new DriverManagerDataSource(url, username, password));
        database = "anime_flow_wallpaper_test_" + UUID.randomUUID().toString().replace("-", "");
        admin.execute("CREATE DATABASE " + database);
        int query = url.indexOf('?');
        String base = query < 0 ? url : url.substring(0, query);
        int separator = base.indexOf('/', base.indexOf("://") + 3);
        if (separator >= 0) base = base.substring(0, separator);
        String options = query < 0 ? "" : url.substring(query);
        var dataSource = new DriverManagerDataSource(base + "/" + database + options, username, password);
        jdbc = new JdbcTemplate(dataSource);
        Path schema = Path.of("../db/anime_flow.sql");
        if (!Files.exists(schema)) schema = Path.of("db/anime_flow.sql");
        String sql = Files.readString(schema);
        for (String table : List.of("bangumi_subject", "bangumi_subject_backdrop_cache",
                "bangumi_subject_tag", "bangumi_subject_relation")) {
            var ddl = Pattern.compile("CREATE TABLE `" + table + "`.*?;", Pattern.DOTALL).matcher(sql);
            assertTrue(ddl.find(), "Missing schema for " + table);
            jdbc.execute(ddl.group());
        }
        var config = new MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        config.addMapper(BangumiSubjectBackdropCacheMapper.class);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(dataSource);
        factory.setConfiguration(config);
        factory.setMapperLocations(new ClassPathResource("mapper/BangumiSubjectBackdropCacheMapper.xml"));
        var template = new SqlSessionTemplate(Objects.requireNonNull(factory.getObject()));
        service = new SubjectWallpaperService(template.getMapper(BangumiSubjectBackdropCacheMapper.class),
                new ObjectMapper());
    }

    @BeforeEach
    void fixtures() {
        for (String table : List.of("bangumi_subject_relation", "bangumi_subject_tag",
                "bangumi_subject_backdrop_cache", "bangumi_subject")) {
            jdbc.execute("DELETE FROM " + table);
        }
        for (int id = 1; id <= 14; id++) {
            jdbc.update("INSERT INTO bangumi_subject(id, type, nsfw, name, score, `rank`) VALUES (?,2,0,?,8,100)",
                    id, "Subject " + id);
            if (id != 1 && id != 6) {
                jdbc.update("""
                        INSERT INTO bangumi_subject_backdrop_cache
                            (subject_id, tmdb_id, backdrops, logos, posters, fetched_at)
                        VALUES (?, 'tv/1', '["https://example.com/backdrop.jpg"]', '[]', '[]', NOW())
                        """, id);
            }
        }
        // Source has no cached images. Multiple relation records must not duplicate candidates.
        jdbc.update("""
                INSERT INTO bangumi_subject_relation(subject_id, relation_type, related_subject_id, `order`)
                VALUES (1,1,2,0), (1,2,2,0), (2,1,1,0), (3,1,1,0)
                """);
        tag(1, 1, "Adventure");
        tag(1, 1, "Fantasy");
        tag(1, 2, "TV");
        tag(4, 1, "Adventure");
        tag(4, 1, "Fantasy");
        tag(4, 2, "TV");
        tag(5, 2, "TV");
        for (int id : List.of(6, 7, 8, 9, 10, 12, 13, 14)) tag(id, 1, "Adventure");
        tag(11, 2, "Adventure"); // Same name in a different tag category is not a match.
        jdbc.update("UPDATE bangumi_subject SET nsfw=1 WHERE id=7");
        jdbc.update("UPDATE bangumi_subject SET type=1 WHERE id=8");
        jdbc.update("UPDATE bangumi_subject_backdrop_cache SET backdrops='[]' WHERE subject_id=9");
        jdbc.update("UPDATE bangumi_subject_backdrop_cache SET backdrops='{}' WHERE subject_id=10");
        jdbc.update("UPDATE bangumi_subject SET `rank`=NULL WHERE id=12");
        jdbc.update("UPDATE bangumi_subject SET `rank`=0 WHERE id=13");
        jdbc.update("UPDATE bangumi_subject SET `rank`=50 WHERE id=14");
    }

    @AfterAll
    void cleanup() {
        if (admin != null && database != null) admin.execute("DROP DATABASE IF EXISTS " + database);
    }

    @Test
    void filtersBeforeRankingAndCountsUniqueSubjectsAcrossBothRelationDirections() {
        var result = service.getRecommendedWallpapers(1, 1, 20);
        assertEquals(List.of(2, 3, 4, 14, 12, 13, 5), ids(result));
        assertEquals(7, result.total());
        assertFalse(result.data().getFirst().getBackdrops().isEmpty());
    }

    @Test
    void pagesPartitionTheSameCandidatesAndRetainTotalsBeyondLastPage() {
        assertEquals(List.of(2, 3, 4), ids(service.getRecommendedWallpapers(1, 1, 3)));
        assertEquals(List.of(14, 12, 13), ids(service.getRecommendedWallpapers(1, 2, 3)));
        var last = service.getRecommendedWallpapers(1, 3, 3);
        assertEquals(List.of(5), ids(last));
        assertEquals(7, last.total());
        var beyond = service.getRecommendedWallpapers(1, 4, 3);
        assertTrue(beyond.data().isEmpty());
        assertEquals(7, beyond.total());
    }

    @Test
    void missingSubjectDoesNotRecommendFromOrphanTagsOrRelations() {
        tag(999, 1, "Adventure");
        jdbc.update("INSERT INTO bangumi_subject_relation VALUES (999,1,2,0)");
        var result = service.getRecommendedWallpapers(999, 1, 20);
        assertTrue(result.data().isEmpty());
        assertEquals(0, result.total());
    }

    @Test
    void unrelatedSubjectHasNoPopularityFallback() {
        assertEquals(0, service.getRecommendedWallpapers(11, 1, 20).total());
    }

    @Test
    void cachedSourceIsExcludedFromItsOwnRecommendations() {
        jdbc.update("""
                INSERT INTO bangumi_subject_backdrop_cache
                    (subject_id, tmdb_id, backdrops, logos, posters, fetched_at)
                VALUES (1, 'tv/1', '["https://example.com/source.jpg"]', '[]', '[]', NOW())
                """);
        var result = service.getRecommendedWallpapers(1, 1, 20);
        assertEquals(7, result.total());
        assertFalse(ids(result).contains(1));
    }

    private void tag(int subjectId, int type, String name) {
        jdbc.update("INSERT INTO bangumi_subject_tag VALUES (?, ?, ?)", subjectId, type, name);
    }

    private List<Integer> ids(PageResponse<SubjectWallpapersVo> result) {
        return result.data().stream().map(SubjectWallpapersVo::getSubjectId).toList();
    }
}
