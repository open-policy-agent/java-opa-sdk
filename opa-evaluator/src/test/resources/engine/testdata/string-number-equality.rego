package sne

in_literal := input.s in [1, 1099511627776, 1.5]

in_inputs := input.s in [input.ni, input.nb, input.nd]

number_in_array_of_input_string := input.ni in [input.s]

number_in_strings := input.ni in input.strs

filter_number_first := [x | some x in input.nums; x == input.s]

filter_string_first := [x | some x in input.nums; input.s == x]

string_equals_number := input.s == input.ni

number_equals_string := input.ni == input.s

string_not_equals_number := input.s != input.ni

number_not_equals_string := input.ni != input.s

set_lookup := {input.ni, input.nb, input.nd}[input.s]

object_lookup := {input.ni: "a", input.nb: "b", input.nd: "c"}[input.s]

conflict_number_first[k] := v if {
  k := "a"
  v := input.ni
}

conflict_number_first[k] := v if {
  k := "a"
  v := input.s
}

conflict_string_first[k] := v if {
  k := "a"
  v := input.s
}

conflict_string_first[k] := v if {
  k := "a"
  v := input.ni
}
