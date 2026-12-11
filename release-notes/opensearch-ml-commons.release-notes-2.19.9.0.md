## Version 2.19.9 Release Notes

Compatible with OpenSearch and OpenSearch Dashboards version 2.19.9

### Bug Fixes

* Restore caller context after model group name lookup in Register Model, fixing access control bypass when no model_group_id is provided ([#5366](https://github.com/opensearch-project/ml-commons/pull/5366))
* Validate access control fields on Update Connector to prevent unauthorized access mode and backend role changes ([#5367](https://github.com/opensearch-project/ml-commons/pull/5367))

### Infrastructure

* Run PR CI without secrets and gate model integration tests on the merge queue ([#5374](https://github.com/opensearch-project/ml-commons/pull/5374))

### Maintenance

* Force all JLine modules to 3.30.15 to address CVE-2026-77420, CVE-2026-77421, and CVE-2026-77422 ([#5360](https://github.com/opensearch-project/ml-commons/pull/5360))
