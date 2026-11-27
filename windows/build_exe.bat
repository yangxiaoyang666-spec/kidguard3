@echo off
pip install -r requirements.txt
pyinstaller --noconsole --onefile --collect-data cv2 --name KidGuard kidguard.py
echo Done. See dist\KidGuard.exe
pause
