@echo off
rem Windows entry point; same arguments as run-tests.sh (see: python run_tests.py --help).
cd /d "%~dp0"
python run_tests.py %*
