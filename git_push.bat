@echo off
setlocal EnableDelayedExpansion
cd /d "%~dp0"
set "REMOTE=deepspace"
set "REPO_URL=https://github.com/evilcatshb/enderio-deepspace-fork.git"
set "BRANCH=deepspace/1.20.1-capacitor-bank-backport"

echo === EnderIO DeepSpace fork GitHub sync ===
where git >nul 2>&1
if errorlevel 1 (echo ERROR: Git is not installed or not on PATH.& exit /b 1)
if not exist ".git" (echo ERROR: This directory is not a Git repository.& exit /b 1)

git remote get-url %REMOTE% >nul 2>&1
if errorlevel 1 (
  git remote add %REMOTE% %REPO_URL%
  if errorlevel 1 exit /b 1
) else (
  for /f "delims=" %%U in ('git remote get-url %REMOTE%') do set "CURRENT_URL=%%U"
  if /i not "!CURRENT_URL!"=="%REPO_URL%" (
    echo ERROR: Remote %REMOTE% points to !CURRENT_URL!, expected %REPO_URL%.
    exit /b 1
  )
)

git switch %BRANCH%
if errorlevel 1 exit /b 1

echo.
echo Staging source changes...
git add -A
if errorlevel 1 exit /b 1

git diff --cached --quiet
if errorlevel 1 (
  git commit -m "Sync Sky of Grind DeepSpace EnderIO fork"
  if errorlevel 1 exit /b 1
) else (
  echo No new local changes to commit.
)

echo.
echo Pushing %BRANCH% to GitHub...
git push -u %REMOTE% %BRANCH%
if errorlevel 1 (echo ERROR: Push failed. Check authentication or remote status.& exit /b 1)

echo.
echo Sync complete: https://github.com/evilcatshb/enderio-deepspace-fork
echo.
exit /b 0
