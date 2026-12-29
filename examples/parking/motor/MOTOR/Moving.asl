this.Direction = direction
if this.Run_timer = UNDEFINED then
  [this.Run_timer] = Create_Timer[]
endif
%generate TIM1:Set_Timer(2, MOTRM2, this); to this.Run_timer
