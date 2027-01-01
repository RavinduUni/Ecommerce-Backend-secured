FROM amazoncorretto:21-alpine-jdk
COPY target/ECommerceApp.jar ECommerceApp.jar
EXPOSE 5000
ENTRYPOINT ["java", "-jar", "ECommerceApp.jar"]