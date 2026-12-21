package dak

direct := data.arr[input.k]

through_variable := v if {
  a := data.arr
  v := a[input.k]
}

nested := data.nested[1][input.k]

overridden := v if {
  v := data.arr[input.k] with data.arr as [7, 8, 9]
}

other_path_overridden := v if {
  v := data.arr[input.k] with data.obj as {"z": 1}
}

object_direct := data.m[input.k]

object_overridden := v if {
  v := data.m[input.k] with data.m as {"2": "y"}
}

object_with_input_value := v if {
  v := data.m[input.k] with input.other as data.m
}

array_with_input_value := v if {
  v := data.arr[input.s] with input.other as data.arr
}

array_with_alias := v if {
  v := data.arr[input.s] with data.alias as data.arr
}

array_with_alias_twice := v if {
  v := data.arr[input.s] with data.alias as data.arr with data.other as data.arr
}

nested_in_with_value := v if {
  v := data.x[0][input.s] with data.x as [[1, 2]]
}

alias_read_back := v if {
  v := data.alias[input.s] with data.alias as data.arr
}

scanned := [v | some i; v := data.nested[i][input.k]]

reread_after_with := x if {
  x := {v | some k in ["a", "b"]; v := data.mm[k][0][input.k]} with data.mm.b as [[5, 6]]
}
