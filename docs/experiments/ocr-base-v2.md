# Building the machine image `ocr-base-v2` by hand (task 6.1 of `ec2-deployment`, 0024, design D10)

Date: 2026-11-14. Region `us-east-1`. `<bucket>` is the value of `s3.bucket` in `config/app.properties`, which is not in git. Built in the console by the student, step by step; this file records every step and command so that the image can be built again.

## Step 1: the build instance

- Launched by the student in the console: instance `i-074b4e6f965aaf7d7`, name `ocr-base-v2-build`, tag `dsp-ocr:test-run=ami-build-20261114`, Ubuntu Server 26.04 LTS x86_64, `t3.micro`, key pair `vockey`, a security group with SSH from `0.0.0.0/0` (needed by EC2 Instance Connect, `aws-environment-test.md`), 8 GiB gp3, instance profile `LabInstanceProfile`, shutdown behavior terminate, credit specification standard.
- Checked before the launch (reported by the student): no instance in `us-east-1` that is not `terminated`.
- Launched on 2026-11-14, about a minute before the student reported the ID.

## Step 2: Java 17 and `time`

Connected with EC2 Instance Connect as `ubuntu`.

```
cat /etc/os-release | head -3        # Ubuntu 26.04.1 LTS, VERSION_ID="26.04"
uname -m                             # x86_64
sudo apt-get update
sudo apt-get install -y openjdk-17-jre-headless time
java -version                        # openjdk version "17.0.21.0.3" 2026-10-24
/usr/bin/time -v true                # works; exit status 0
```

- `time` 1.9-0.4 was already installed in the Ubuntu image; `apt-get` only marked it as manually installed.
- `openjdk-17-jre-headless` is 17.0.21.0.3+1-1~26.04.1, from `resolute-updates/universe`, with its 21 dependencies (206 MB on disk).

## Step 3: the AWS CLI

The AWS CLI v2 from the official installer (not the `apt` package), so that the version is the one AWS publishes.

```
sudo apt-get install -y unzip curl   # curl was already there; unzip 6.0-29ubuntu1 installed
cd /tmp
curl -s "https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip" -o awscliv2.zip
unzip -q awscliv2.zip
sudo ./aws/install                   # installed to /usr/local/bin/aws
aws --version                        # aws-cli/2.40.3 Python/3.14.8 Linux/7.0.0-1016-aws exe/x86_64.ubuntu.26
aws s3 ls s3://<bucket>/   # no output, no error (see the exit status below)
```

No key was given to the CLI: the credentials come from the instance profile.

```
aws s3 ls s3://<bucket>/ ; echo "exit=$?"            # no output, exit=0 (the bucket is empty)
aws s3api head-bucket --bucket <bucket> ; echo "exit=$?"   # BucketRegion us-east-1, exit=0
```

- Found: the instance profile gives access to the bucket. The empty output of `ls` is an empty bucket, with exit status 0.

## Step 4: `eng.traineddata` of `tessdata` in `/opt/tessdata` (0014)

```
sudo mkdir -p /opt/tessdata
sudo curl -L -s -o /opt/tessdata/eng.traineddata https://github.com/tesseract-ocr/tessdata/raw/main/eng.traineddata
ls -l /opt/tessdata                      # 23466654 bytes, root:root, -rw-r--r--
sha256sum /opt/tessdata/eng.traineddata  # daa0c97d651c19fba3b25e81317cd697e9908c8208090c94c3905381c23fc047
file /opt/tessdata/eng.traineddata       # data
```

- Source (see the next section for the checks): the `main` branch of `https://github.com/tesseract-ocr/tessdata` on 2026-11-14 (the version `tessdata`, not `tessdata_fast` or `tessdata_best`). The branch can change, so the SHA-256 above is what a later build must match.

## Step 5: cleaning, and the checks of design D10 on the instance

```
rm -rf /tmp/aws /tmp/awscliv2.zip
sudo apt-get clean
history -c
java -version | head -1                  # openjdk version "17.0.21.0.3" 2026-10-24
aws --version                            # aws-cli/2.40.3 Python/3.14.8 Linux/7.0.0-1016-aws exe/x86_64.ubuntu.26
aws s3api head-bucket --bucket <bucket>   # BucketRegion us-east-1, exit 0
ls -l /opt/tessdata/eng.traineddata      # 23466654 bytes
/usr/bin/time -v true | head -1          # Command being timed: "true"
df -h / | tail -1                        # /dev/root 6.7G, used 2.7G, free 4.0G (40%)
```

- All five checks of D10 pass on the instance: Java 17, the AWS CLI, access to the bucket with the instance profile, `/opt/tessdata/eng.traineddata`, and `/usr/bin/time -v`.

## Step 6: the image

- Created by the student in the console from `i-074b4e6f965aaf7d7` (Actions, Image and templates, Create image), named `ocr-base-v2`, without the "no reboot" option.
- Result: `ami-0247297c5341a7583`, state `available` in `us-east-1` (reported by the student on 2026-11-14).

## Step 7: the end

- The build instance was terminated by the student; every instance in `us-east-1` and in `us-west-2` is `terminated` (checked by the student in the console).
- The student set `ami.id` in `config/app.properties` (not in git) to `ami-0247297c5341a7583`.
- `mvnw.cmd -Paws-leftovers verify` passed on 2026-11-14 (`AwsLeftoversTest` and `Ec2LeftoversTest`, 2 tests, no failure).
