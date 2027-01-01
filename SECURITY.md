# Security Policy

## Supported versions

Releases are numbered `major.minor.patch`. On this page, a minor version means all releases that share the major and
minor numbers: minor version 42.6 is 42.6.0, 42.6.1, and every later 42.6.x patch release.

| Version | Status | What we release |
| ------- | ------ | --------------- |
| Newest 42.x minor version | Full support | Features, bug fixes, and security fixes |
| Older 42.x minor versions, for five years after the `.0` release of the next minor version | Security support | Security fixes; other fixes at the maintainers' discretion |
| All other versions | End of life | Backports on request, case by case |

Security support for a minor version ends five years after the `.0` release of the next minor version. For example,
security support for 42.6.x ends five years after the release of 42.7.0. The newest minor version has no end date: its
five years start only when the next minor version is released.

While a minor version has security support, we intend to backport security fixes to it without waiting for anyone to
ask, including fixes for the libraries the driver bundles. This is a volunteer project, so it is not a guarantee: if a
fix would require reworking large parts of an older version, we may leave it out and say so in the advisory. A fix for
42.6.x ships as a 42.6.x patch release, so applying it does not require upgrading to 42.7.x. We may also backport a fix
for a bug we judge too serious to leave in such a version.

Upgrading to a newer minor version should not require code or configuration changes. If you cannot upgrade and need a
fix backported to an older version, open an issue or write to the mailing list and explain what keeps you on that
version. We consider each request case by case, and a backport is not guaranteed.

## Reporting a vulnerability

Please send reports of security issues to pgsql-jdbc-security@lists.postgresql.org.
