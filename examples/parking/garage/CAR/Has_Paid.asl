paid = FALSE
space = this->R2
if space != UNDEFINED then
  stay = this and space->R2.STAY
  if stay.Payment = PAID then
    paid = TRUE
  endif
endif
