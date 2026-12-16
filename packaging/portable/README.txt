K8s Panel - Windows portable edition
====================================

Requirements: Windows 10/11 64-bit. No Java / Node / Redis needed.

1. Extract the whole zip to a normal folder (not inside the zip viewer).
2. Edit config\application.yml: OIDC, Kubernetes API, ClickHouse and Grafana addresses.
   The machine must be able to reach all of them.
3. Double-click start.bat. The browser opens automatically once the panel is ready.
   Default address: http://localhost:8080  (change PANEL_PORT in start.bat if needed)
4. Close the console window to stop the panel.

Files
  start.bat               launcher
  config\application.yml  environment settings
  runtime\                bundled Java runtime
  app\panel.jar           backend
  web\                    frontend
  data\audit-reports\     generated audit reports
  logs\panel.log          log file

Notes
  * Sessions are kept in memory: restarting the panel requires logging in again.
  * Allow start.bat through the Windows firewall if other computers need to open the panel.
