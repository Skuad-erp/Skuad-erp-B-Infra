#!/usr/bin/env python3
"""Print the fixed-service SSM Command document for the integration EC2 host."""

import argparse
import json


DOCUMENT_NAMES = {
    "gateway": "SkuadDeployGatewayV1",
    "user-auth": "SkuadDeployUserAuthV1",
    "item": "SkuadDeployItemV1",
    "inventory": "SkuadDeployInventoryV1",
    "procurement": "SkuadDeployProcurementV1",
    "sales": "SkuadDeploySalesV1",
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("service", choices=DOCUMENT_NAMES)
    parser.add_argument("--name", action="store_true", help="print the SSM document name")
    args = parser.parse_args()

    if args.name:
        print(DOCUMENT_NAMES[args.service])
        return

    command = f'exec /usr/local/sbin/skuad-deploy-service {args.service} "$SSM_ImageSha" "$SSM_RunNumber"'
    document = {
        "schemaVersion": "2.2",
        "description": f"Deploy only SKUad {args.service} on the integration EC2 instance.",
        "parameters": {
            "ImageSha": {"type": "String", "allowedPattern": "^[0-9a-f]{40}$", "interpolationType": "ENV_VAR"},
            "RunNumber": {"type": "String", "allowedPattern": "^[1-9][0-9]{0,14}$", "interpolationType": "ENV_VAR"},
        },
        "mainSteps": [
            {
                "action": "aws:runShellScript",
                "name": "deployService",
                "precondition": {"StringEquals": ["platformType", "Linux"]},
                "inputs": {"timeoutSeconds": "620", "runCommand": ["set -eu", command]},
            }
        ],
    }
    print(json.dumps(document, indent=2))


if __name__ == "__main__":
    main()
