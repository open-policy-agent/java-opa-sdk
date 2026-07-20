package rbac

# Representative role-based access control policy used by the benchmark suite.
# Roles are assigned to users and permissions are attached to roles; both live in
# data (see data.json). A request is allowed when the user holds a role that grants
# the requested action on the requested resource, or when the user is an admin.

default allow := false

allow if {
	some role in data.user_roles[input.user]
	some perm in data.role_permissions[role]
	perm.action == input.action
	perm.resource == input.resource
}

allow if user_is_admin

user_is_admin if "admin" in data.user_roles[input.user]
