// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.api;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.AbstractJacksonHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.exc.PropertyBindingException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks the JSON body of every request to a controller of this package before it is bound: a field that the request does not have
 * and a value of the wrong type are refused with the name of the field. A misspelled field would otherwise be left out without a
 * word, and the request would do something else than it says.
 *
 * <p>The check is here and not a setting of the {@link JsonMapper}: the mapper is the one of the whole application, which also
 * reads answers of other services and bodies that a browser may extend. The advice applies by the package of the controller, so a
 * new controller needs nothing of its own.
 */
@ControllerAdvice(basePackageClasses = ApiRequestBodies.class)
@RequiredArgsConstructor
public class ApiRequestBodies extends RequestBodyAdviceAdapter {

    /** The body that was read for the check, for the converter that binds it. */
    private record CheckedBody(InputStream content, HttpHeaders headers) implements HttpInputMessage {

        @Override
        public InputStream getBody() {
            return content;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }

    private final JsonMapper json;

    @Override
    public boolean supports(MethodParameter parameter, Type targetType,
            Class<? extends HttpMessageConverter<?>> converterType) {
        return AbstractJacksonHttpMessageConverter.class.isAssignableFrom(converterType);
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage message, MethodParameter parameter, Type targetType,
            Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        byte[] content = message.getBody().readAllBytes();
        try {
            json.readerFor(json.constructType(targetType)).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readValue(content);
        } catch (PropertyBindingException unknown) {
            throw ValidationException.invalid(pathOf(unknown), ValidationReason.UNKNOWN_ARGUMENT, unknown);
        } catch (MismatchedInputException wrong) {
            Class<?> wanted = wrong.getTargetType();
            if (wanted == null || wrong.getPath().isEmpty()) {
                throw unreadable(wrong, message);
            }
            throw ValidationException.invalid(pathOf(wrong), ValidationReason.WRONG_TYPE, wrong, wanted.getSimpleName());
        } catch (JacksonException malformed) {
            throw unreadable(malformed, message);
        }
        return new CheckedBody(new ByteArrayInputStream(content), message.getHeaders());
    }

    private static HttpMessageNotReadableException unreadable(JacksonException failure, HttpInputMessage message) {
        return new HttpMessageNotReadableException("the body is not the JSON of the request", failure, message);
    }

    /** Where in the body the failure is, as the caller wrote it: {@code attributes[0].name}. */
    private static String pathOf(JacksonException failure) {
        StringBuilder path = new StringBuilder();
        for (JacksonException.Reference step : failure.getPath()) {
            if (step.getIndex() >= 0) {
                path.append('[').append(step.getIndex()).append(']');
            } else if (step.getPropertyName() != null) {
                path.append(path.isEmpty() ? "" : ".").append(step.getPropertyName());
            }
        }
        return path.toString();
    }
}
