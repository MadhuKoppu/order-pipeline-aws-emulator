# AWS Emulator container image.
#
# AWS does not publish a prebuilt image; this is the Dockerfile from
# https://docs.aws.amazon.com/emulator/latest/userguide/getting-started-docker.html
# with one change: EMULATOR_ARCH lets Apple Silicon / arm64 hosts pick the aarch64 RPM.
#
#   docker build -t aws-emulator docker/                                  # x86_64
#   docker build -t aws-emulator --build-arg EMULATOR_ARCH=aarch64 docker/ # arm64
FROM public.ecr.aws/amazonlinux/amazonlinux:2023-minimal

ARG EMULATOR_ARCH=x86_64
ADD https://downloads.aws.com/aws-emulator/packages/aws-emulator/LTS/latest/aws-emulator-${EMULATOR_ARCH}.rpm /tmp/aws-emulator.rpm
RUN rpm -i /tmp/aws-emulator.rpm && rm /tmp/aws-emulator.rpm \
    && mkdir -p /home/emulator && chown 1000 /home/emulator

USER 1000

# The emulator listens on 127.0.0.1 by default, which inside a container is
# unreachable from the host. EMULATOR_BIND_ADDRESS=0.0.0.0 makes it listen on
# the container's interfaces; start-emulator.sh still publishes the port on the
# host's 127.0.0.1 only, so it is not exposed to the network.
ENV HOME=/home/emulator EMULATOR_BIND_ADDRESS=0.0.0.0

ENTRYPOINT ["aws-emulator"]
