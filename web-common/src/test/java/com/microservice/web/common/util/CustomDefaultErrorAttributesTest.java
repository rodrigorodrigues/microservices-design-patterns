package com.microservice.web.common.util;

import java.util.Map;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@ExtendWith(MockitoExtension.class)
class CustomDefaultErrorAttributesTest {

    @Test
    void testGetErrorAttributes() {
        CustomDefaultErrorAttributes customDefaultErrorAttributes = new CustomDefaultErrorAttributes();

        MockHttpServletRequest request = new MockHttpServletRequest();
        String name = DefaultErrorAttributes.class.getName() + ".ERROR";
        request.setAttribute(name, new RuntimeException("Connection refused!"));
        Map<String, Object> errorAttributes = customDefaultErrorAttributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults());

        Assertions.assertThat(errorAttributes.get("status")).isEqualTo(500);
        Assertions.assertThat(errorAttributes.get("timestamp")).isNotNull();
        Assertions.assertThat(errorAttributes.get("error")).isNotNull();
        Assertions.assertThat(errorAttributes.get("message").toString()).contains("Connection refused!");

        request.setAttribute(name, new BadCredentialsException("user is locked!"));
        errorAttributes = customDefaultErrorAttributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults());
        Assertions.assertThat(errorAttributes.get("status")).isEqualTo(401);

        request.setAttribute(name, new ResponseStatusException(HttpStatus.NOT_FOUND));
        errorAttributes = customDefaultErrorAttributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults());
        Assertions.assertThat(errorAttributes.get("status")).isEqualTo(404);

        request.setAttribute(name, new HttpMessageNotReadableException("JSON parse error", (HttpInputMessage) null));
        errorAttributes = customDefaultErrorAttributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults());
        Assertions.assertThat(errorAttributes.get("status")).isEqualTo(400);

        request.setAttribute(name, new NoResourceFoundException(HttpMethod.GET, "/.well-known/openid-configuration", ".well-known/openid-configuration"));
        errorAttributes = customDefaultErrorAttributes.getErrorAttributes(new ServletWebRequest(request), ErrorAttributeOptions.defaults());
        Assertions.assertThat(errorAttributes.get("status")).isEqualTo(404);
    }
}
