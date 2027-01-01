[![Test Workflow](https://github.com/opensearch-project/ml-commons/workflows/Build%20and%20Test%20ml-commons/badge.svg)](https://github.com/opensearch-project/ml-commons/actions)
[![codecov](https://codecov.io/gh/opensearch-project/ml-commons/branch/main/graph/badge.svg)](https://codecov.io/gh/opensearch-project/ml-commons)
[![IntegTest Coverage](https://img.shields.io/codecov/c/github/opensearch-project/ml-commons/main?flag=ml-commons-integtest&label=IntegTest%20coverage)](https://codecov.io/gh/opensearch-project/ml-commons)
[![Documentation](https://img.shields.io/badge/api-reference-blue.svg)](https://opensearch.org/docs/latest/ml-commons-plugin/api/)
[![Chat](https://img.shields.io/badge/chat-on%20forums-blue)](https://forum.opensearch.org/c/plugins/ml/46)
![PRs welcome!](https://img.shields.io/badge/PRs-welcome!-success)

<img src="https://opensearch.org/assets/brand/SVG/Logo/opensearch_logo_default.svg" height="64px"/>

<!-- TOC -->

- [OpenSearch Machine Learning Commons](#opensearch-machine-learning-commons)
- [Features](#features)
- [Getting Started](#getting-started)
- [Related Plugins](#related-plugins)
- [Background](#background)
- [Contributing](#contributing)
- [Code of Conduct](#code-of-conduct)
- [Security](#security)
- [License](#license)
- [Copyright](#copyright)

<!-- /TOC -->

## OpenSearch Machine Learning Commons

ML Commons is the machine learning plugin for OpenSearch. It lets you connect to externally hosted models such as Amazon Bedrock, OpenAI and Cohere, run models inside your cluster, and build AI agents that use your OpenSearch data. Features such as semantic search, conversational search, and retrieval-augmented generation (RAG) are built on top of it.

For developers, it gives a common way to add ML features to OpenSearch: it builds on open-source ML libraries and manages ML tasks and resources, so each feature does not have to build its own.

## Features

* **Remote models**: Connect to externally hosted models, such as Amazon Bedrock, Amazon SageMaker, OpenAI, and Cohere, through connectors. Ready-to-use connector blueprints are in [docs/remote_inference_blueprints](docs/remote_inference_blueprints).
* **Local models**: Register and deploy text embedding, sparse encoding, cross-encoder, and question-answering models (TorchScript and ONNX) inside the cluster. See [pretrained models](https://opensearch.org/docs/latest/ml-commons-plugin/pretrained-models/).
* **Model management**: Register, deploy, undeploy, and version models, and control who can use them with model groups. See [model access control](docs/model_access_control.md).
* **Agents and tools**: Build flow, conversational, and plan-execute-reflect agents that call tools such as search, index mapping, and other models. See [agent framework tutorials](docs/tutorials/agent_framework).
* **Agentic memory**: Store and search short-term and long-term memory for agents in memory containers, with retention policies. See [agentic memory tutorials](docs/tutorials/agentic_memory).
* **MCP**: Connect agents to external Model Context Protocol (MCP) servers, and expose OpenSearch tools through the built-in MCP server (turned off by default). See [using MCP tools](https://opensearch.org/docs/latest/ml-commons-plugin/agents-tools/mcp/index/).
* **Search integrations**: Power semantic search, conversational search, agentic search, reranking, and ML inference processors. See [ML inference tutorials](docs/tutorials/ml_inference) and [rerank tutorials](docs/tutorials/rerank).
* **Batch inference**: Run offline batch predictions with remote models. See [Batch Predict API](https://opensearch.org/docs/latest/ml-commons-plugin/api/model-apis/batch-predict/).
* **Guardrails**: Check model input and output against your rules. See [guardrails tutorials](docs/tutorials/guardrails).
* **Classic ML algorithms**: Train and predict with built-in algorithms such as k-means, linear regression, and Random Cut Forest. See [supported algorithms](https://opensearch.org/docs/latest/ml-commons-plugin/algorithms/).

## Getting Started

* [ML Commons documentation](https://opensearch.org/docs/latest/ml-commons-plugin/)
* [API reference](https://opensearch.org/docs/latest/ml-commons-plugin/api/)
* [Tutorials](docs/tutorials)
* [Remote inference guide](docs/tutorials/remote_inference.md)
* [How to add a new ML function](docs/how-to-add-new-function.md)
* [Release notes](release-notes): what changed in each release.

## Related Plugins

Other OpenSearch plugins build on ML Commons:

* [neural-search](https://github.com/opensearch-project/neural-search): semantic, hybrid, and sparse search using ML Commons models.
* [flow-framework](https://github.com/opensearch-project/flow-framework): templates that set up connectors, models, and agents in one step.
* [skills](https://github.com/opensearch-project/skills): extra tools for ML Commons agents.

## Background

ML Commons started as a shared library so that OpenSearch features could use machine learning without each building its own. It was motivated by use cases such as forecasting, root cause analysis in DevOps, and machine learning in SIEM. The original problem statement and design are in the [ML Commons RFC](docs/ml-rfc.md).

## Contributing

See [developer guide](DEVELOPER_GUIDE.md) and [how to contribute to this project](CONTRIBUTING.md).

For how CI runs on pull requests, see [GitHub CI/CD workflow](DEVELOPER_GUIDE.md#github-cicd-workflow-approval).

## Code of Conduct

This project has adopted the [Amazon Open Source Code of Conduct](CODE_OF_CONDUCT.md). For more information see the [Code of Conduct FAQ](https://aws.github.io/code-of-conduct-faq), or contact [opensource-codeofconduct@amazon.com](mailto:opensource-codeofconduct@amazon.com) with any additional questions or comments.

## Security

If you discover a potential security issue in this project we ask that you notify OpenSearch Security directly via email to security@opensearch.org. Please do **not** create a public GitHub issue.

## License

This project is licensed under the [Apache v2.0 License](LICENSE).

## Copyright

Copyright OpenSearch Contributors. See [NOTICE](NOTICE.txt) for details.
