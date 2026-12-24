package com.dotran.oms.inventory.infrastructure.rest.exception;

import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.inventory.domain.exception.InsufficientStockException;
import com.dotran.oms.inventory.domain.exception.InvalidQuantityException;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.NonNull;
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
