package com.unifiedmedia.cms.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class WebConfigTest {
    @Test
    void rejectsCrossOriginRequestsAndPreservesSameOriginRequests() throws Exception {
        var filter = new WebConfig().corsFilter();
        var sameOrigin = new MockHttpServletRequest("POST", "/api/preview");
        sameOrigin.setServerName("127.0.0.1");
        sameOrigin.setServerPort(5297);
        sameOrigin.addHeader("Origin", "http://127.0.0.1:5297");
        var sameOriginChain = new MockFilterChain();
        filter.doFilter(sameOrigin, new MockHttpServletResponse(), sameOriginChain);
        assertThat(sameOriginChain.getRequest()).isSameAs(sameOrigin);

        for (String method : new String[]{"GET", "OPTIONS"}) {
            var request = new MockHttpServletRequest(method, "/api/preview");
            request.addHeader("Origin", "https://unrelated.example");
            if ("OPTIONS".equals(method)) request.addHeader("Access-Control-Request-Method", "GET");
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(request, response, chain);
            assertThat(response.getStatus()).isEqualTo(403);
            assertThat(response.getHeader("Access-Control-Allow-Origin")).isNull();
            assertThat(chain.getRequest()).isNull();
        }
    }
}
