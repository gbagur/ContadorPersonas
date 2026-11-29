@echo off
rem Abre el panel web del contador de peatones.
rem Prueba primero la IP fija y, si no responde, el nombre contador.local.
setlocal
set "IP=192.168.1.245"
set "PUERTO=8080"

curl.exe -s -m 3 -o nul "http://%IP%:%PUERTO%/api/status"
if %errorlevel%==0 (
    start "" "http://%IP%:%PUERTO%/"
    exit /b 0
)

curl.exe -s -m 3 -o nul "http://contador.local:%PUERTO%/api/status"
if %errorlevel%==0 (
    start "" "http://contador.local:%PUERTO%/"
    exit /b 0
)

echo.
echo No se encontro el contador en la red.
echo  - Verifica que la app este en marcha (boton Iniciar).
echo  - Verifica que el celular este conectado al mismo Wi-Fi.
echo  - Si cambio la IP, edita la linea "set IP=" de este archivo
echo    con la direccion que muestra la app.
echo.
pause
