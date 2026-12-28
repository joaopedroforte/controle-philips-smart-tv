@echo off
rem Duplo-clique: sobe o servidor de casting e abre o controle no navegador.
rem Feche esta janela para parar o servidor.
cd /d "%~dp0"
if not exist "midia" mkdir "midia"
echo.
echo  Coloque seus videos/fotos na pasta "midia" ao lado deste arquivo.
echo  O navegador vai abrir sozinho. Feche esta janela para parar.
echo.
python "%~dp0philips-cast.py" "%~dp0midia"
pause
