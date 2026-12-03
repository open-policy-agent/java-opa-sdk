package test.log

import rego.v1

# Defined for every event: false keeps it, true drops it.
default drop_default := false

drop_default if input.input.user == "bob"

# A set rather than a boolean, which OPA does not treat as a drop, however many elements it has.
drop_not_boolean contains input.input.user
