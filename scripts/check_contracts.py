#!/usr/bin/env python3
"""Check contract structure, local references, and migration registration offline.

Requires Ruby's standard YAML library in addition to Python 3.
"""
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]


def references(value, document, path):
    if isinstance(value, dict):
        for key, child in value.items():
            if key == '$ref':
                if not isinstance(child, str) or not child.startswith('#/'):
                    raise ValueError(f'{path}: unsupported reference {child!r}')
                target = document
                for part in child[2:].split('/'):
                    part = part.replace('~1', '/').replace('~0', '~')
                    if not isinstance(target, dict) or part not in target:
                        raise ValueError(f'{path}: unresolved reference {child}')
                    target = target[part]
            references(child, document, path)
    elif isinstance(value, list):
        for child in value:
            references(child, document, path)


def check():
    paths = sorted((ROOT / 'contracts/openapi').glob('*.yaml'))
    if not paths:
        raise ValueError('No OpenAPI contracts found')
    ruby = "require 'yaml'; require 'json'; puts JSON.generate(ARGV.map { |f| YAML.safe_load(File.read(f), aliases: true) })"
    parsed = subprocess.run(['ruby', '-e', ruby, *map(str, paths)], check=True, capture_output=True, text=True)
    for path, document in zip(paths, json.loads(parsed.stdout)):
        if not isinstance(document, dict) or not str(document.get('openapi', '')).startswith('3.0.'):
            raise ValueError(f'{path}: expected OpenAPI 3.0')
        info = document.get('info', {})
        if not info.get('title') or not info.get('version') or not isinstance(document.get('paths'), dict):
            raise ValueError(f'{path}: missing info or paths')
        references(document, document, path)
    schemas = sorted((ROOT / 'contracts/events').glob('*.schema.json'))
    if not schemas:
        raise ValueError('No event schemas found')
    for path in schemas:
        schema = json.loads(path.read_text())
        if schema.get('$schema') != 'https://json-schema.org/draft/2020-12/schema' or schema.get('type') != 'object':
            raise ValueError(f'{path}: expected a draft 2020-12 object schema')
        if not set(schema.get('required', [])).issubset(schema.get('properties', {})):
            raise ValueError(f'{path}: required property missing from properties')
        references(schema, schema, path)
    migration_dir = ROOT / 'services/financial-core/src/main/resources/db/migration'
    actual = sorted(p.name for p in migration_dir.glob('*.sql'))
    migrator = (ROOT / 'services/financial-core/src/main/java/io/meridian/financial/persistence/SchemaMigrator.java').read_text()
    registered = re.findall(r'"(V\d+__[^"/]+\.sql)"', migrator)
    versions = [re.fullmatch(r'V(\d{3})__[a-z0-9_]+\.sql', name) for name in actual]
    if not actual or not all(versions) or len({m.group(1) for m in versions}) != len(actual):
        raise ValueError('Invalid or duplicate migration versions')
    if actual != registered:
        raise ValueError('Migration files differ from ordered SchemaMigrator registration')
    print(f'Checked {len(paths)} OpenAPI documents, {len(schemas)} event schemas and {len(actual)} migrations')


if __name__ == '__main__':
    try:
        check()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print(f'Contract check failed: {error}', file=sys.stderr)
        if isinstance(error, subprocess.CalledProcessError):
            print(error.stderr, file=sys.stderr)
        sys.exit(1)
