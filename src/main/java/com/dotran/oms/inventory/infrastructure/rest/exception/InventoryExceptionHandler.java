package com.dotran.oms.inventory.infrastructure.rest.exception;

import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.inventory.application.service.AvailabilityBusyException;
import com.dotran.oms.inventory.domain.exception.IdempotencyKeyReusedException;
import com.dotran.oms.inventory.domain.exception.InsufficientStockException;
import com.dotran.oms.inventory.domain.exception.InvalidQuantityException;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.infrastructure.persistence.TransientDbFailures;
import jakarta.persistence.PersistenceException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.NonNull;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;

import java.time.Instant;

/**
 * inventory-service's error answers, ahead of oms-core's advice (HIGHEST_PRECEDENCE: with two advices of the same type, which
 * one runs first is otherwise undefined).
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
public class InventoryExceptionHandler extends GlobalExceptionHandler {

    /** Codes are API: renaming one is BREAKING. */
    public static final String INSUFFICIENT_STOCK = "INSUFFICIENT_STOCK";
    public static final String STOCK_BUSY = "STOCK_BUSY";

    /** The key of an earlier, applied adjustment with other content (BR-INV-12). Expected traffic: one INFO line. */
    @ExceptionHandler(value = IdempotencyKeyReusedException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse idempotencyKeyReusedException(IdempotencyKeyReusedException ex, HttpServletRequest request) {
        log.info("Stock adjustment refused: code={}", ex.getCode());

        return errorResponse(HttpStatus.CONFLICT, ex, request);
    }

    /**
     * A lock wait or deadline that ran out, or a connection that died under a transaction, on any endpoint: 503 and try again. Any
     * other database failure, such as no connection at all, stays oms-core's 500.
     * {@link PersistenceException} too: a call on the {@code EntityManager} itself (the refresh of an adjust) is not translated
     * to Spring's exceptions, only those through a Spring Data repository or {@code JdbcTemplate} are.
     */
    @ExceptionHandler({DataAccessException.class, TransactionException.class, PersistenceException.class})
    public ResponseEntity<ErrorResponse> database(RuntimeException ex, HttpServletRequest request) {
        if (!TransientDbFailures.isTransient(ex)) {
            return ResponseEntity.internalServerError().body(handleUnexpected(ex, request));
        }
        log.warn("Database busy, answered 503: {}", ex.getClass().getSimpleName());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header(HttpHeaders.RETRY_AFTER, "1")
                .body(ErrorResponse.builder()
                        .error("Busy, try again")
                        .code(STOCK_BUSY)
                        .timestamp(Instant.now())
                        .status(HttpStatus.SERVICE_UNAVAILABLE.value())
                        .path(request.getRequestURI())
                        .build());
    }

    /** Too many cart reads at once (ADR 0011): 503 {@code AVAILABILITY_BUSY} with {@code Retry-After}; one INFO line. */
    @ExceptionHandler(AvailabilityBusyException.class)
    public ResponseEntity<ErrorResponse> availabilityBusy(AvailabilityBusyException ex, HttpServletRequest request) {
        log.info("Availability read refused: no permit");
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(AvailabilityBusyException.RETRY_AFTER_SECONDS))
                .body(ErrorResponse.builder()
                        .error(ex.getMessage())
                        .code(AvailabilityBusyException.CODE)
                        .timestamp(Instant.now())
                        .status(HttpStatus.SERVICE_UNAVAILABLE.value())
                        .path(request.getRequestURI())
                        .build());
    }

    /** A missing inventory or a refused caller, the same answer. Expected traffic: one INFO line, no stack trace. */
    @ExceptionHandler(value = InventoryNotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse inventoryNotFoundException(InventoryNotFoundException ex, HttpServletRequest request) {
        log.info("Not found: {}", ex.getMessage());

        return errorResponse(HttpStatus.NOT_FOUND, ex, request);
    }

    /**
     * oms-core's answer, without its log line: that one prints the rejected value, here a seller's free text, which any
     * signed-in caller can send (the body is checked before the membership).
     */
    @Override
    @NonNull
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  @NonNull HttpHeaders headers,
                                                                  @NonNull HttpStatusCode status,
                                                                  @NonNull WebRequest request) {
        log.info("Validation failed: {} field error(s)", ex.getBindingResult().getFieldErrorCount());
        ErrorResponse body = ErrorResponse.builder()
                .error("Validation failed")
                .errors(ex.getBindingResult().getFieldErrors().stream()
                        .map(error -> error.getField() + ": " + error.getDefaultMessage()).toList())
                .timestamp(Instant.now())
                .status(HttpStatus.BAD_REQUEST.value())
                .path(((ServletWebRequest) request).getRequest().getRequestURI())
                .build();
        return new ResponseEntity<>(body, HttpStatus.BAD_REQUEST);
    }

    @ExceptionHandler(value = InsufficientStockException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse insufficientStockException(InsufficientStockException ex, HttpServletRequest request) {
        this.logError(ex);

        return ErrorResponse.builder()
                .error(ex.getMessage())
                .code(INSUFFICIENT_STOCK)
                .timestamp(Instant.now())
                .status(HttpStatus.CONFLICT.value())
                .path(request.getRequestURI())
                .build();
    }

    @ExceptionHandler(value = InvalidQuantityException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse invalidQuantityException(InvalidQuantityException ex, HttpServletRequest request) {
        this.logError(ex);

        return ErrorResponse.builder()
                .error(ex.getMessage())
                .timestamp(Instant.now())
                .status(HttpStatus.BAD_REQUEST.value())
                .path(request.getRequestURI())
                .build();
    }
}
