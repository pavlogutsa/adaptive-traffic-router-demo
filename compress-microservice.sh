#!/usr/bin/env bash
set -euo pipefail

PROJECT_NAME="$(basename "$(pwd)")"
TIMESTAMP="$(date +%Y%m%d-%H%M%S)"
ARCHIVE_NAME="${PROJECT_NAME}-review-${TIMESTAMP}.tar.gz"

echo "📦 Creating review archive: ${ARCHIVE_NAME}"

# Build list of files/directories that exist
FILES_TO_INCLUDE=()

# Check each file/directory and add to list if it exists
[ -e "src" ] && FILES_TO_INCLUDE+=("src")
[ -e "pom.xml" ] && FILES_TO_INCLUDE+=("pom.xml")
[ -e ".mvn" ] && FILES_TO_INCLUDE+=(".mvn")
[ -e "mvnw" ] && FILES_TO_INCLUDE+=("mvnw")
[ -e "mvnw.cmd" ] && FILES_TO_INCLUDE+=("mvnw.cmd")
[ -e ".gitignore" ] && FILES_TO_INCLUDE+=(".gitignore")
[ -e ".editorconfig" ] && FILES_TO_INCLUDE+=(".editorconfig")
[ -e ".cursor" ] && FILES_TO_INCLUDE+=(".cursor")
[ -e "docs" ] && FILES_TO_INCLUDE+=("docs")
[ -e "helm" ] && FILES_TO_INCLUDE+=("helm")
[ -e "k8s" ] && FILES_TO_INCLUDE+=("k8s")

# Include Maven module directories (these contain the actual source code)
[ -e "cnam-router-api" ] && FILES_TO_INCLUDE+=("cnam-router-api")
[ -e "cnam-router-common" ] && FILES_TO_INCLUDE+=("cnam-router-common")

# Include other important directories
[ -e ".github" ] && FILES_TO_INCLUDE+=(".github")
[ -e ".bandwidth" ] && FILES_TO_INCLUDE+=(".bandwidth")
[ -e ".env-template" ] && FILES_TO_INCLUDE+=(".env-template")
[ -e "CHANGELOG.md" ] && FILES_TO_INCLUDE+=("CHANGELOG.md")

# Add glob patterns that match existing files
shopt -s nullglob
FILES_TO_INCLUDE+=("README"*)
FILES_TO_INCLUDE+=("Dockerfile"*)
FILES_TO_INCLUDE+=("docker-compose"*)
shopt -u nullglob

if [ ${#FILES_TO_INCLUDE[@]} -eq 0 ]; then
  echo "❌ Error: No files found to include in archive"
  exit 1
fi

tar \
  --exclude='./target' \
  --exclude='./.git' \
  --exclude='./.idea' \
  --exclude='./.vscode' \
  --exclude='./node_modules' \
  --exclude='./dist' \
  --exclude='./build' \
  --exclude='./out' \
  --exclude='./.DS_Store' \
  --exclude='./*.log' \
  --exclude='./tmp' \
  --exclude='./.gradle' \
  --exclude='./*.iml' \
  --exclude='./coverage' \
  --exclude='./.classpath' \
  --exclude='./.project' \
  --exclude='./.settings' \
  -czf "${ARCHIVE_NAME}" \
  "${FILES_TO_INCLUDE[@]}"

echo "✅ Archive created: ${ARCHIVE_NAME}"
