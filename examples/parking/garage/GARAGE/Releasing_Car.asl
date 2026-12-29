# plate comes from event PARKG2:Car_Leaves
car = find-only CAR where Plate = plate
space = car->R2
if space != UNDEFINED then
  stay = car and space->R2.STAY
  if stay.Payment = PAID then
    unlink car R2 space
    delete stay
    this.Free_spaces = this.Free_spaces + 1
    %generate E_PARKG4:Car_Left(plate, space.Number);
  endif
endif
