package com.company.grc.service;

import com.company.grc.GrcApplication;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Constructor;

import static org.junit.jupiter.api.Assertions.*;

class ExternalApiTimeoutTest {

    @Test
    void testDefaultAndExternalRestTemplateTimeoutsAreProperlyBounded() {
        GrcApplication app = new GrcApplication();

        RestTemplate aiDefault = app.restTemplate();
        SimpleClientHttpRequestFactory aiFactory = (SimpleClientHttpRequestFactory) aiDefault.getRequestFactory();
        assertEquals(15_000, ReflectionTestUtils.getField(aiFactory, "connectTimeout"));
        assertEquals(120_000, ReflectionTestUtils.getField(aiFactory, "readTimeout"));

        RestTemplate externalApi = app.externalApiRestTemplate();
        SimpleClientHttpRequestFactory extFactory = (SimpleClientHttpRequestFactory) externalApi.getRequestFactory();
        assertEquals(10_000, ReflectionTestUtils.getField(extFactory, "connectTimeout"));
        assertEquals(20_000, ReflectionTestUtils.getField(extFactory, "readTimeout"));
    }

    @Test
    void testRpacpcAndDeepvueUseBoundedExternalApiRestTemplate() throws Exception {
        RpacpcApiService rpacpcDefault = new RpacpcApiService();
        RestTemplate rpacpcRest = (RestTemplate) ReflectionTestUtils.getField(rpacpcDefault, "restTemplate");
        assertNotNull(rpacpcRest);
        SimpleClientHttpRequestFactory rpacpcFactory = (SimpleClientHttpRequestFactory) rpacpcRest.getRequestFactory();
        assertEquals(10_000, ReflectionTestUtils.getField(rpacpcFactory, "connectTimeout"));
        assertEquals(20_000, ReflectionTestUtils.getField(rpacpcFactory, "readTimeout"));

        Constructor<RpacpcApiService> rpacpcCtor = RpacpcApiService.class.getConstructor(RestTemplate.class);
        Qualifier rpacpcQualifier = rpacpcCtor.getParameters()[0].getAnnotation(Qualifier.class);
        assertNotNull(rpacpcQualifier);
        assertEquals("externalApiRestTemplate", rpacpcQualifier.value());

        Constructor<DeepvueApiService> deepvueCtor = DeepvueApiService.class.getConstructor(RestTemplate.class, ObjectMapper.class);
        Qualifier deepvueQualifier = deepvueCtor.getParameters()[0].getAnnotation(Qualifier.class);
        assertNotNull(deepvueQualifier);
        assertEquals("externalApiRestTemplate", deepvueQualifier.value());
    }
}
