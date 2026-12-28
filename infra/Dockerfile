# Společný pro všechny služby. Kontext je <služba>/build/libs s jedním spustitelným jarem.
FROM eclipse-temurin:25-jre-noble AS layers
WORKDIR /build
COPY *.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --destination out

FROM eclipse-temurin:25-jre-noble
WORKDIR /app
# Knihovny se mění málo, proto mají vlastní vrstvu a při nasazení se znovu nepřenáší.
COPY --from=layers /build/out/dependencies/ ./
COPY --from=layers /build/out/spring-boot-loader/ ./
COPY --from=layers /build/out/snapshot-dependencies/ ./
COPY --from=layers /build/out/application/ ./
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70", "-jar", "app.jar"]
