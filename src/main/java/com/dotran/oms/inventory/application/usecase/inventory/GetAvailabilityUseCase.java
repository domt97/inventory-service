package com.dotran.oms.inventory.application.usecase.inventory;

import com.dotran.oms.inventory.application.command.GetAvailabilityCmd;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityDto;

/** What of a cart can be bought now, for cart-service. Indicative (BR-CRT-03): nothing is held. */
public interface GetAvailabilityUseCase {

    AvailabilityDto get(GetAvailabilityCmd cmd);
}
