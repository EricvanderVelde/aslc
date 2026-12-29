garage = create GARAGE with Name = "Central" & Free_spaces = 2

space = create SPACE with Number = 1
kind = create CHARGING_SPACE with Power = 11
link garage R1 space
link space R3 kind

space = create SPACE with Number = 2
kind = create NORMAL_SPACE
link garage R1 space
link space R3 kind
