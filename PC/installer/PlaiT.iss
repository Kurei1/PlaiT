[Setup]
AppId={{8F4C7F12-7E5C-4D3A-9C4E-6B9F30A512A1}
AppName=PlaiT PC
AppVersion=0.1.0
AppVerName=PlaiT PC 0.1.0
AppPublisher=Kurei
AppPublisherURL=https://github.com/Kurei1/PlaiT
AppSupportURL=https://github.com/Kurei1/PlaiT/issues
DefaultDirName={autopf}\PlaiT
DefaultGroupName=PlaiT PC
AllowNoIcons=yes
LicenseFile=..\..\LICENSE
OutputDir=..\dist
OutputBaseFilename=PlaiT-PC-Setup-0.1.0
SetupIconFile=plait.ico
UninstallDisplayIcon={app}\PlaiT.exe
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"
Name: "french"; MessagesFile: "compiler:Languages\French.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"

[Files]
Source: "..\target\release\plait-app.exe"; DestDir: "{app}"; DestName: "PlaiT.exe"; Flags: ignoreversion
Source: "plait.ico"; DestDir: "{app}"; Flags: ignoreversion
Source: "staging\yt-dlp.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "..\..\LICENSE"; DestDir: "{app}"; DestName: "LICENSE.txt"; Flags: ignoreversion

[Icons]
Name: "{group}\PlaiT PC"; Filename: "{app}\PlaiT.exe"; IconFilename: "{app}\plait.ico"
Name: "{group}\Uninstall PlaiT PC"; Filename: "{uninstallexe}"
Name: "{autodesktop}\PlaiT PC"; Filename: "{app}\PlaiT.exe"; IconFilename: "{app}\plait.ico"; Tasks: desktopicon

[Run]
Filename: "{app}\PlaiT.exe"; Description: "{cm:LaunchProgram,PlaiT PC}"; Flags: nowait postinstall skipifsilent
