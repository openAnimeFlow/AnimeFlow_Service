package com.ligg.flowclient.controller;

import com.ligg.common.handler.GlobalExceptionHandler;
import com.ligg.common.thirdparty.bangumi.enums.WallpaperSort;
import com.ligg.common.utils.Utils;
import com.ligg.flowclient.mapper.BangumiSubjectBackdropCacheMapper;
import com.ligg.flowclient.module.dto.SubjectWallpaperRow;
import com.ligg.flowclient.service.SubjectWallpaperService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.validation.beanvalidation.MethodValidationInterceptor;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class WallpaperRecommendationsTest {
    private final BangumiSubjectBackdropCacheMapper mapper = mock(BangumiSubjectBackdropCacheMapper.class);
    private LocalValidatorFactoryBean validator;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var controller = new WallpapersController(new SubjectWallpaperService(mapper, new ObjectMapper()));
        validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        var proxy = new ProxyFactory(controller);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new MethodValidationInterceptor(validator.getValidator()));
        var conversion = new DefaultFormattingConversionService();
        conversion.addConverter(String.class, WallpaperSort.class, WallpaperSort::fromValue);
        mvc = standaloneSetup(proxy.getProxy()).setControllerAdvice(new GlobalExceptionHandler())
                .setConversionService(conversion).setValidator(validator).build();
    }

    @AfterEach
    void cleanup() {
        validator.close();
    }

    @Test
    void defaultsReturnWallpaperItemsWithConvertedImagesAndCompactPagination() throws Exception {
        var row = new SubjectWallpaperRow();
        row.setSubjectId(42);
        row.setName("Example");
        row.setBackdrops("[\"https://example.com/backdrop.jpg\", null, \"\"]");
        row.setLogos("[]");
        row.setPosters("[\"https://example.com/poster.jpg\"]");
        when(mapper.countRecommendedWallpaperSubjects(1)).thenReturn(21L);
        when(mapper.selectRecommendedWallpaperSubjects(1, 20, 0L)).thenReturn(List.of(row));

        mvc.perform(get("/api/wallpapers/recommend").param("subjectId", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").doesNotExist())
                .andExpect(jsonPath("$.data.total").value(21))
                .andExpect(jsonPath("$.data.totalPages").doesNotExist())
                .andExpect(jsonPath("$.data.data[0].subjectId").value(42))
                .andExpect(jsonPath("$.data.data[0].nameCn").value(""))
                .andExpect(jsonPath("$.data.data[0].backdrops.length()").value(1))
                .andExpect(jsonPath("$.data.data[0].backdrops[0]")
                        .value(Utils.imgUrlToWsrvCdn("https://example.com/backdrop.jpg")))
                .andExpect(jsonPath("$.data.data[0].logos").isEmpty())
                .andExpect(jsonPath("$.data.data[0].posters[0]")
                        .value(Utils.imgUrlToWsrvCdn("https://example.com/poster.jpg")));
    }

    @Test
    void customPaginationUsesRequestedOffset() throws Exception {
        when(mapper.countRecommendedWallpaperSubjects(1)).thenReturn(21L);
        when(mapper.selectRecommendedWallpaperSubjects(1, 10, 10L)).thenReturn(List.of());
        mvc.perform(get("/api/wallpapers/recommend").param("subjectId", "1")
                        .param("page", "2").param("pageSize", "10"))
                .andExpect(jsonPath("$.data.page").value(2))
                .andExpect(jsonPath("$.data.pageSize").doesNotExist())
                .andExpect(jsonPath("$.data.totalPages").doesNotExist());
        verify(mapper).selectRecommendedWallpaperSubjects(1, 10, 10L);
    }

    @ParameterizedTest
    @CsvSource({"0,1", "20,2", "21,2147483647"})
    void emptyOrOutOfRangePagesKeepTotalsAndSkipListQuery(long total, int page) throws Exception {
        when(mapper.countRecommendedWallpaperSubjects(1)).thenReturn(total);
        mvc.perform(get("/api/wallpapers/recommend").param("subjectId", "1")
                        .param("page", Integer.toString(page)))
                .andExpect(jsonPath("$.data.data").isEmpty())
                .andExpect(jsonPath("$.data.page").value(page))
                .andExpect(jsonPath("$.data.total").value(total))
                .andExpect(jsonPath("$.data.pageSize").doesNotExist())
                .andExpect(jsonPath("$.data.totalPages").doesNotExist());
        verify(mapper, never()).selectRecommendedWallpaperSubjects(anyInt(), anyInt(), anyLong());
    }

    @ParameterizedTest
    @CsvSource({"subjectId,0", "subjectId,-1", "subjectId,abc", "page,0", "page,-1",
            "pageSize,0", "pageSize,51"})
    void invalidParametersAreRejected(String parameter, String value) throws Exception {
        var request = get("/api/wallpapers/recommend");
        if (!parameter.equals("subjectId")) request.param("subjectId", "1");
        mvc.perform(request.param(parameter, value)).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(mapper);
    }

    @Test
    void subjectIdIsRequired() throws Exception {
        mvc.perform(get("/api/wallpapers/recommend")).andExpect(jsonPath("$.code").value(400));
        verifyNoInteractions(mapper);
    }

    @Test
    void existingWallpaperEndpointStillUsesItsOwnQuery() throws Exception {
        mvc.perform(get("/api/wallpapers"))
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.pageSize").doesNotExist())
                .andExpect(jsonPath("$.data.totalPages").doesNotExist())
                .andExpect(jsonPath("$.data.total").value(0));
        verify(mapper).countWallpaperSubjects();
        verifyNoMoreInteractions(mapper);
    }
}
