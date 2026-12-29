# plate comes from event PARKG1:Car_Arrives
car = find-one CAR where Plate = plate
if car = UNDEFINED then
  car = create CAR with Plate = plate
endif

[parked] = PARKC1:Is_Parked[] on car
if parked = TRUE then
  %generate E_PARKG3:Already_Parked(plate);
else
  [space] = PARKS1:Find_Free[]
  if space = UNDEFINED then
    %generate E_PARKG2:Garage_Full(plate);
  else
    stay = create STAY with Arrived_at = current-time & Payment = UNPAID
    link car R2 space using stay
    this.Free_spaces = this.Free_spaces - 1
    %generate E_PARKG1:Car_Parked(plate, space.Number);
  endif
endif
