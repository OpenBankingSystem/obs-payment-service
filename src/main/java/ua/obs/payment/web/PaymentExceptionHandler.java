package ua.obs.payment.web;

import jakarta.validation.ConstraintViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import ua.obs.payment.application.PaymentValidationProblem;
import ua.obs.payment.domain.PaymentProblem;

@RestControllerAdvice
public class PaymentExceptionHandler {
    @ExceptionHandler(PaymentValidationProblem.class)
    ResponseEntity<PaymentValidationErrorResponse> validation(PaymentValidationProblem problem) {
        return ResponseEntity.status(problem.httpStatus()).body(new PaymentValidationErrorResponse(problem.code(), problem.issues()));
    }

    @ExceptionHandler(PaymentProblem.class)
    ResponseEntity<PaymentErrorResponse> problem(PaymentProblem problem) {
        return ResponseEntity.status(problem.httpStatus()).body(new PaymentErrorResponse(problem.code()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class,
            MissingRequestHeaderException.class, ConstraintViolationException.class, HandlerMethodValidationException.class})
    ResponseEntity<PaymentErrorResponse> invalid(Exception exception) {
        return ResponseEntity.badRequest().body(new PaymentErrorResponse("INVALID_REQUEST"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<PaymentErrorResponse> methodNotAllowed(HttpRequestMethodNotSupportedException exception) {
        return ResponseEntity.status(405).body(new PaymentErrorResponse("METHOD_NOT_ALLOWED"));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<PaymentErrorResponse> unsupportedMedia(HttpMediaTypeNotSupportedException exception) {
        return ResponseEntity.status(415).body(new PaymentErrorResponse("UNSUPPORTED_MEDIA_TYPE"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<PaymentErrorResponse> notFound(NoResourceFoundException exception) {
        return ResponseEntity.status(404).body(new PaymentErrorResponse("RESOURCE_NOT_FOUND"));
    }

    @ExceptionHandler({DataIntegrityViolationException.class, OptimisticLockingFailureException.class,
            PessimisticLockingFailureException.class})
    ResponseEntity<PaymentErrorResponse> conflict(Exception exception) {
        return ResponseEntity.status(409).body(new PaymentErrorResponse("PERSISTENCE_CONFLICT"));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<PaymentErrorResponse> unavailable(DataAccessException exception) {
        return ResponseEntity.status(503).body(new PaymentErrorResponse("PERSISTENCE_UNAVAILABLE"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<PaymentErrorResponse> unexpected(Exception exception) {
        return ResponseEntity.internalServerError().body(new PaymentErrorResponse("INTERNAL_ERROR"));
    }
}
