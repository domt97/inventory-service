package com.dotran.oms.inventory.application.service;

/** No permit for another cart read within the wait (ADR 0011): 503 {@code AVAILABILITY_BUSY}, no connection was asked for. */
public class AvailabilityBusyException extends RuntimeException {

    public static final String CODE = "AVAILABILITY_BUSY";
    public static final int RETRY_AFTER_SECONDS = 1;

    public AvailabilityBusyException() {
        super("Too many availability reads at the moment, try again");
    }
}
