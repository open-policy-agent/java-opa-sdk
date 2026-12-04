package policy["pr-check_test"]

import data.policy["pr-check"] as pr_check

test_source_change_runs_tests if {
	pr_check.run_tests with input as [{"filename": "opa-evaluator/src/main/java/com/example/Evaluator.java"}]
}

test_build_file_change_runs_tests if {
	pr_check.run_tests with input as [{"filename": "gradle.properties"}]
}

test_workflow_change_runs_tests if {
	pr_check.run_tests with input as [{"filename": ".github/workflows/pull-request.yml"}]
}

test_unrecognized_file_runs_tests if {
	pr_check.run_tests with input as [{"filename": "capabilities/0.9.0.json"}]
}

test_documentation_only_skips_tests if {
	not pr_check.run_tests with input as [
		{"filename": "README.md"},
		{"filename": "opa-services/README.md"},
		{"filename": "LICENSE"},
	]
}

test_documentation_with_code_runs_tests if {
	pr_check.run_tests with input as [
		{"filename": "CHANGELOG.md"},
		{"filename": "opa-services/src/test/java/com/example/ServiceTest.java"},
	]
}

test_license_only_matches_the_root_file if {
	pr_check.run_tests with input as [{"filename": "opa-services/LICENSE"}]
}

test_no_files_skips_tests if {
	not pr_check.run_tests with input as []
}
