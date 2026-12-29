# plate comes from event GATEB1:Car_Arrives
if this.Side = EXIT then
  # Leaving does not need a permit
  [allowed] = E_GATE2:May_Leave[plate]
  if allowed = TRUE then
    %generate E_GATEB7:Car_Departed(this.Number, plate);
    %generate GATEB2:Access_Granted(); to this
  else
    %generate E_GATEB6:Exit_Refused(this.Number, plate);
    %generate GATEB3:Access_Refused(); to this
  endif
else
  permit = find-one PERMIT where Plate = plate
  if permit = UNDEFINED then
    %generate E_GATEB3:Refused(this.Number, plate);
    %generate GATEB3:Access_Refused(); to this
  else
    [allowed, reason] = E_GATE1:May_Enter[plate]
    if allowed = TRUE then
      %generate E_GATEB5:Car_Admitted(this.Number, plate);
      %generate GATEB2:Access_Granted(); to this
    else
      %generate E_GATEB4:Entry_Refused(this.Number, plate, reason);
      %generate GATEB3:Access_Refused(); to this
    endif
  endif
endif
