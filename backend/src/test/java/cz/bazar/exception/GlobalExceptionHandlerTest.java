package cz.bazar.exception;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Mapování klientských chyb na jednotný {code, messageCs} tvar místo 500. */
class GlobalExceptionHandlerTest {

  private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

  @Test
  void typeMismatchIs400() {
    var ex = new MethodArgumentTypeMismatchException("abc", Long.class, "id", null, null);
    var res = handler.handleTypeMismatch(ex);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(res.getBody()).containsEntry("code", "VALIDATION_ERROR");
  }

  @Test
  void missingParamIs400() {
    var ex = new MissingServletRequestParameterException("year", "int");
    var res = handler.handleMissingParam(ex);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(res.getBody()).containsEntry("code", "VALIDATION_ERROR");
  }

  @Test
  void unreadableBodyIs400() {
    HttpInputMessage input = new HttpInputMessage() {
      @Override public java.io.InputStream getBody() {
        return new java.io.ByteArrayInputStream("{broken".getBytes(StandardCharsets.UTF_8));
      }
      @Override public HttpHeaders getHeaders() { return new HttpHeaders(); }
    };
    var ex = new HttpMessageNotReadableException("bad json", input);
    var res = handler.handleUnreadable(ex);
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(res.getBody()).containsEntry("code", "VALIDATION_ERROR");
  }

  @Test
  void oversizedUploadIs400FileTooLarge() {
    var res = handler.handleUploadTooLarge(new MaxUploadSizeExceededException(5242881L));
    assertThat(res.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(res.getBody()).containsEntry("code", "FILE_TOO_LARGE");
  }
}
