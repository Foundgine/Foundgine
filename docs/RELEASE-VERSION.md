# Release version

The repository's current source/package version is **3.4.10**.

The version is defined centrally for each SDK:
- .NET: `Directory.Build.props` (`VersionPrefix`)
- Java: `src/java/pom.xml` (`revision`)

Enterprise samples and CI consume the same Foundgine package version. When preparing a release, update both central definitions together, then update the changelog and release-facing documentation in the same change. Do not independently bump a sample, website page, or integration repository to a different Foundgine version.

Historical changelog entries retain the version of the release they describe. References to the current package version must match the central definitions above.
