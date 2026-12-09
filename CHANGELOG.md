# Changelog

All notable changes to this project will be documented in this file.

## [1.3.5] - 2026-12-09
### Security
- **Breaking:** `knownHosts` is now required. Previously an empty `knownHosts` (the default) accepted any host key, so the connector sent its credentials to whatever answered at the host and port. `validate()` now fails when `knownHosts` has no valid entry; `init()` and Test connection report why. Existing configurations without `knownHosts` stop starting after the upgrade until `knownHosts` or `acceptAnyHostKey` is set.
- Blank, comment and unreadable `knownHosts` lines no longer count as entries.

### Added
- New property `acceptAnyHostKey` (default `false`) deliberately restores the old behaviour of accepting any host key. It applies only while `knownHosts` is empty.

### Fixed
- `knownHosts` entries for a port other than 22 (`[host]:port`, as written by `ssh-keyscan -p`) never matched because the port was ignored. Host names are now compared in lower case, as OpenSSH does.
- Persistent shell recovers from a dead shell, connection or stderr flood:
  - Output that ends before the end marker (shell or connection closed mid-command) is now a `ConnectorIOException` instead of being returned as the command's output (an update or delete with an empty success response used to "succeed").
  - An `IOException` while writing the command is reported and logged as a connection error instead of an immediate "SSH shell command timed out".
  - `checkAlive()` also fails when the shell's session is closed, so the pool replaces the instance.
  - A session whose shell failed to start or was closed is closed, and the next operation starts a new one (previously `NullPointerException` or writes to the dead shell).
  - `dispose()` runs the dispose script only in an already open shell (it no longer starts a shell and runs the preload script just for that) and always disconnects, even when the dispose script fails.
  - The shell's stderr is now read and logged at debug level. Previously more than about 2 MB on stderr filled the channel window and blocked stdout until the timeout.
- PowerShell (`shellType` `powershell`, persistent shell): a terminating error in the called script (`throw`, any error with `$ErrorActionPreference = 'Stop'`, a parameter binding error), `break`/`continue` outside a loop, or a parse error no longer leaves the operation waiting for `sshResponseTimeout`. The command runs on its own line between marker lines and a stopped command is reported at once as `<generalFatalErrorMessage> The command stopped before its end: ...` (an error also when `generalFatalErrorMessage` is not configured). Other shell types keep the single line.
  - Input lines echoed by Windows PowerShell over Win32-OpenSSH are recognised and skipped.
  - Output written without a line end (`Write-Host -NoNewline`) is no longer joined with the next prompt's echo.
  - Cursor-key mode escape sequences written by pwsh 7 are removed from the output.
- Unexpected script output fails clearly:
  - A search header without the `icfsUid` or `icfsName` column is a `ConnectorException` naming the missing column (was `NullPointerException`).
  - Create output with a header and no value row is an `InvalidCreateScriptOutputException` with the output (was `ArrayIndexOutOfBoundsException`).
  - An attribute with an empty value list or no value now sends `scriptEmptyAttribute` (was `UnsupportedOperationException` / `NullPointerException`).
- A search now stops when `ResultsHandler.handle()` returns `false`; previously a full search kept passing objects after midPoint asked it to stop.
- Disposing one pooled connector instance no longer clears the shared schema cache, which caused a `NullPointerException` in other instances and needless schema rebuilds. The cache is still refreshed when the schema file's hash changes.

## [1.3.4] - 2026-12-08
### Security
- PowerShell parameter values are now sent as single-quoted literals (shellType `powershell`). Previously they were wrapped in double quotes, so PowerShell expanded `$name` and `$(...)` inside them and a value could run code on the target host. Single-quote characters (including the typographic ones PowerShell accepts) are doubled; line breaks are sent outside the quotes as `` `r ``/`` `n `` so the command stays on one line and the persistent shell no longer waits for more input. Other shell types are unchanged.

### Added
- `remoteCharset` now accepts the Windows console OEM code pages `IBM437` (en-US) and `IBM850` (most Western European systems). Windows PowerShell started by Win32-OpenSSH reads and writes the console's OEM code page, so any other charset garbled non-ASCII text in persistent-shell mode.

## [1.3.3] - 2026-10-05
### Security
- BouncyCastle 1.80 → 1.86 (transitive via sshj, pinned in dependencyManagement)
- Jackson 2.19.4 → 2.21.7 (jackson-core, jackson-databind; jackson-annotations 2.21), managed via jackson-bom
### Added
- maven-enforcer-plugin rule: build fails if BouncyCastle < 1.86, jackson-core/databind < 2.21.7, or legacy BC artifacts are resolved
- GitHub Actions build.yml: runs `mvn verify` on every PR and push to main

## [1.3.2] - 2026-04-10
### Added
- Comprehensive test framework (143 tests) with embedded Apache MINA SSHD server
  - Unit tests for response parsing, command building, schema loading, config validation
  - Integration tests for exec mode and persistent shell mode (preload, dispose, CRUD cycle)
  - Sample configuration validation for all 4 existing samples
- TestNG groups support: `mvn test` runs all, `mvn test -DtestGroups=unit` for unit only

### Changed
- slf4j version bump from 2.0.5 to 2.0.17
- TestNG dependency scoped to test
- Added test dependencies: Apache MINA SSHD 2.15.0, EdDSA 0.3.0 (test scope only, not shipped in connector JAR)

### Removed
- Legacy test classes (TestClient, TestProcessor, TestSshResponseHandler, TestUniversalSchemaHandler)

## [1.3.1] - 2025-12-14
### Added
- new connectorConfiguration (native) Properties:
    - remoteCharset: enforce different charset encoding for SSH connection (persistent mode)See [RemoteCharset ➜](samples/MicrosoftExchange/Exchange-OnPrem-Persistent-Shell/sshd_config-enforce-encoding.md)
        - with connectorConfiguration **'usePersistentShell'** == true
    - connectTimeout: define initial connect timeout in seconds


- Full configuration Sample for persistentShell Microsoft Exchange onPrem:
    - mailUser
    - mailContact
    - mailBoxCloud
    - mailBoxOnpRem


- added new 'dynamicConfiguration.json' property **disposeScript**
    - used for cleanup/closing opened Exchange sessions if fatal error occurs that result in midPoint dispose of connector See [Base Script DisposeSession Method](samples/MicrosoftExchange/Exchange-OnPrem-Persistent-Shell/baseScript.ps1)

### Fixed
- NonPersistent shell configuration resulted in 'sessionIsUsedUp' error.

## [1.3.0] - 2025-07-01
### Added
- new dynamicConfiguration.json Properties:
  - generalFatalErrorMessage: Usable if scripts throw unexpected error in CRUD operations
  - preloadScript: absolute path to the preloadScript works only in conjunction with resource configuration **'usePersistentShell'** == true
- Persistent shell functionality (Tested only on Windows):
    - by setting resource configuration **'usePersistentShell'** connector will create reusable session, in addition to this if dynamicConfiguration.json has **'preloadScript'** defined, preloadScript get executed each time new session is spawned this results in massive performance boost in Powershell Connect-Exchange, Connect-MsGraph since they're executed only once per persistent session, consecutive requests like executeQuery by id take 200-600ms. See [Exchange Online preload script guide ➜](samples/MicrosoftExchange/Exchange-Online-Persistent-Shell:DistLists-Management/preloadScript-guide.md)
- sshj version bump to 0.40.0

### Fixed
- unknownUid error handling for searchOp

## [1.2.4] - 2025-05-24
### Added
- Validation of configuration Properties
- PrivateKeyFilePath configuration property
- Private/pubKey Authentication

### Fixed
- Reverted accidental deletion of UnknownUid & AlreadyExists exception
- proper Message properties for configuration properties

### Removed
- unused BouncyCastle dependency

## [1.2.3] - 2025-05-15
### Added

- SSH_RESPONSE_TIMEOUT as configuration property
- proper Message properties for configuration properties

## [1.2.2] - 2025-04-01
### Fixed

- nullValue replace  based on connectorConfig 'scriptEmptyAttribute' for singleValue attributes


## [1.2.1] - 2025-02-27
### Fixed

- incorrect null value handling in executeQuery for multiValued attributes.


## [1.2.0] - 2025-01-09

### Added

- public release

[1.3.2]: https://github.com/inalogy/ssh-connector/releases/tag/v1.3.2
[1.3.1]: https://github.com/inalogy/ssh-connector/releases/tag/v1.3.1
[1.3.0]: https://github.com/inalogy/ssh-connector/releases/tag/v1.3.0
[1.2.4]: https://github.com/inalogy/ssh-connector/releases/tag/v1.2.4
[1.2.3]: https://github.com/inalogy/ssh-connector/releases/tag/v1.2.3
[1.2.2]: https://github.com/inalogy/ssh-connector/releases/tag/v1.2.2
[1.2.1]: https://github.com/inalogy/ssh-connector/releases/tag/v1.2.1
[1.2.0]: https://github.com/inalogy/ssh-connector/releases/tag/v1.2.0
