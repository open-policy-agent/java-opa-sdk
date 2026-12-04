package policy["pr-check"]

# The PR test job runs the whole Gradle suite, as the release workflow does, unless every changed
# file is documentation. Gating tests per module missed modules that depend on the changed one
# (opa-services after an opa-evaluator change), so any file not recognized as documentation runs
# everything.
default run_tests := false

run_tests if {
	some changed_file in input
	not documentation(changed_file.filename)
}

documentation(filename) if endswith(filename, ".md")

documentation("LICENSE")
