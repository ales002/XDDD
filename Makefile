# Define variables
APP_NAME = myide
JAR_FILE = target/javafx-ide-1.0-SNAPSHOT.jar

# Autodetect the Operating System to use the correct package manager
ifneq (,$(wildcard /etc/debian_version))
	OS := Debian
	INSTALL_DEPS := sudo apt-get update && sudo apt-get install -y maven openjdk-17-jdk
else ifneq (,$(wildcard /etc/arch-release))
	OS := Arch Linux
	INSTALL_DEPS := sudo pacman -Sy --noconfirm maven jdk17-openjdk
else
	OS := Unknown
	INSTALL_DEPS := echo "Unsupported OS. Please install Maven and JDK 17 manually."
endif

# .PHONY tells Make that these aren't physical files on the hard drive
.PHONY: all deps build run install clean

# Default command if you just type 'make'
all: build

# Installs Maven and Java based on your distro
deps:
	@echo "Detected OS: $(OS). Installing dependencies..."
	$(INSTALL_DEPS)

# Compiles the Java code into the Fat JAR
build:
	@echo "Compiling the IDE..."
	mvn clean package

# Builds and then immediately runs the app locally
run: build
	@echo "Running $(APP_NAME)..."
	java -jar $(JAR_FILE)

# Installs the app globally so you can type 'myide' from anywhere
install: build
	@echo "Installing $(APP_NAME) globally..."
	@sudo mkdir -p /opt/$(APP_NAME)
	@sudo cp $(JAR_FILE) /opt/$(APP_NAME)/$(APP_NAME).jar
	@sudo sh -c 'printf "#!/bin/bash\njava -jar /opt/$(APP_NAME)/$(APP_NAME).jar \"\$$@\"\n" > /usr/local/bin/$(APP_NAME)'
	@sudo chmod +x /usr/local/bin/$(APP_NAME)
	@echo "Success! You can now type '$(APP_NAME)' in your terminal from any folder."

# Cleans up the target directory
clean:
	@echo "Cleaning project..."
	mvn clean