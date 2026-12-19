package dev.emitkit.spec.naming;

import static dev.emitkit.spec.naming.Language.CSHARP;
import static dev.emitkit.spec.naming.Language.GO;
import static dev.emitkit.spec.naming.Language.JAVA;
import static dev.emitkit.spec.naming.Language.KOTLIN;
import static dev.emitkit.spec.naming.Language.PYTHON;
import static dev.emitkit.spec.naming.Language.TYPESCRIPT;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class NameStrategyTest {

  @ParameterizedTest
  @CsvSource({
    // raw,          ts.member,   py.member,   java.member, ts.type,   py.file,    java.file
    "user-id,        userId,      user_id,     userId,      UserId,    user_id,    UserId",
    "HTTPServer,     httpServer,  http_server, httpServer,  HttpServer,http_server,HttpServer",
    "list_pets,      listPets,    list_pets,   listPets,    ListPets,  list_pets,  ListPets",
    "2fa,            _2fa,        _2fa,        _2fa,        _2fa,      _2fa,       _2fa"
  })
  void converts(
      String raw,
      String tsMember,
      String pyMember,
      String javaMember,
      String tsType,
      String pyFile,
      String javaFile) {
    var ts = NameStrategy.forLanguage(TYPESCRIPT);
    var py = NameStrategy.forLanguage(PYTHON);
    var java = NameStrategy.forLanguage(JAVA);

    assertThat(ts.member(raw)).isEqualTo(tsMember);
    assertThat(py.member(raw)).isEqualTo(pyMember);
    assertThat(java.member(raw)).isEqualTo(javaMember);
    assertThat(ts.type(raw)).isEqualTo(tsType);
    assertThat(py.file(raw)).isEqualTo(pyFile);
    assertThat(java.file(raw)).isEqualTo(javaFile);
  }

  @Test
  void typeScriptFileStemIsKebabCase() {
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).file("HTTPServer")).isEqualTo("http-server");
  }

  @Test
  void reservedWordsAreEscaped() {
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).member("delete")).isEqualTo("delete_");
    assertThat(NameStrategy.forLanguage(PYTHON).member("class")).isEqualTo("class_");
    assertThat(NameStrategy.forLanguage(JAVA).member("class")).isEqualTo("class_");
    assertThat(NameStrategy.forLanguage(JAVA).type("Object"))
        .isEqualTo("Object_"); // clashes with java.lang
    assertThat(NameStrategy.forLanguage(PYTHON).member("None"))
        .isEqualTo("none"); // snake makes it safe
  }

  @ParameterizedTest
  @CsvSource({
    "TYPESCRIPT, delete, true",
    "TYPESCRIPT, Error, true",
    "TYPESCRIPT, object, false",
    "PYTHON, self, true",
    "PYTHON, match, true",
    "PYTHON, None, true",
    "PYTHON, none, false",
    "JAVA, String, true",
    "JAVA, Override, true",
    "JAVA, string, false",
    "TYPESCRIPT, await, true",
    "TYPESCRIPT, arguments, true",
    "TYPESCRIPT, eval, true",
    "JAVA, yield, true"
  })
  void isReservedMatchesLanguageWords(Language language, String name, boolean reserved) {
    assertThat(NameStrategy.forLanguage(language).isReserved(name)).isEqualTo(reserved);
  }

  @Test
  void typeScriptTypesEscapeErrorAndPromise() {
    var ts = NameStrategy.forLanguage(TYPESCRIPT);
    assertThat(ts.type("Error")).isEqualTo("Error_");
    assertThat(ts.type("Promise")).isEqualTo("Promise_");
  }

  @Test
  void pythonEscapesSelfAndSoftKeywords() {
    var py = NameStrategy.forLanguage(PYTHON);
    assertThat(py.member("self")).isEqualTo("self_");
    assertThat(py.member("match")).isEqualTo("match_");
  }

  @Test
  void javaEscapesStringAndOverrideTypes() {
    var java = NameStrategy.forLanguage(JAVA);
    assertThat(java.type("String")).isEqualTo("String_");
    assertThat(java.type("override")).isEqualTo("Override_");
    assertThat(java.member("string")).isEqualTo("string"); // only the Pascal type clashes
  }

  @Test
  void digitPrefixIsAppliedBeforeReservedCheck() {
    assertThat(NameStrategy.forLanguage(JAVA).member("2class")).isEqualTo("_2class");
    assertThat(NameStrategy.forLanguage(PYTHON).file("2import")).isEqualTo("_2import");
  }

  @Test
  void splitsAcronymsDigitsAndConsecutiveSeparators() {
    var ts = NameStrategy.forLanguage(TYPESCRIPT);
    var py = NameStrategy.forLanguage(PYTHON);
    assertThat(ts.member("getHTTPResponse")).isEqualTo("getHttpResponse");
    assertThat(py.member("getHTTPResponse")).isEqualTo("get_http_response");
    assertThat(ts.member("v2Api")).isEqualTo("v2Api");
    assertThat(py.member("v2Api")).isEqualTo("v2_api");
    assertThat(ts.member("a--b")).isEqualTo("aB");
    assertThat(py.member("a--b")).isEqualTo("a_b");
  }

  @Test
  void fileStemsFollowLanguageConventions() {
    var ts = NameStrategy.forLanguage(TYPESCRIPT);
    var py = NameStrategy.forLanguage(PYTHON);
    var java = NameStrategy.forLanguage(JAVA);
    assertThat(ts.file("list_pets")).isEqualTo("list-pets");
    assertThat(ts.file("delete")).isEqualTo("delete"); // kebab stems are never escaped
    assertThat(py.file("list_pets")).isEqualTo("list_pets");
    assertThat(py.file("import")).isEqualTo("import_");
    assertThat(py.file("self")).isEqualTo("self_");
    assertThat(java.file("object")).isEqualTo("Object_");
    assertThat(java.file("object")).isEqualTo(java.type("object")); // Java file == type
  }

  @ParameterizedTest
  @CsvSource({
    "repos/list-for-org, reposListForOrg, repos_list_for_org, reposListForOrg, ReposListForOrg",
    "+1, _1, _1, _1, _1",
    "@type, type, type_, type, Type",
    "foo:bar, fooBar, foo_bar, fooBar, FooBar",
    "$ref, ref, ref, ref, Ref",
    "user[name], userName, user_name, userName, UserName"
  })
  void sanitisesWireNamesToValidIdentifiers(
      String raw, String tsMember, String pyMember, String javaMember, String javaType) {
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).member(raw)).isEqualTo(tsMember);
    assertThat(NameStrategy.forLanguage(PYTHON).member(raw)).isEqualTo(pyMember);
    assertThat(NameStrategy.forLanguage(JAVA).member(raw)).isEqualTo(javaMember);
    assertThat(NameStrategy.forLanguage(JAVA).type(raw)).isEqualTo(javaType);
  }

  @ParameterizedTest
  @ValueSource(strings = {"_", "---", ""})
  void wordlessNamesFallBackToValue(String raw) {
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).member(raw)).isEqualTo("value");
    assertThat(NameStrategy.forLanguage(PYTHON).member(raw)).isEqualTo("value");
    assertThat(NameStrategy.forLanguage(JAVA).member(raw)).isEqualTo("value");
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).type(raw)).isEqualTo("Value");
    assertThat(NameStrategy.forLanguage(JAVA).type(raw)).isEqualTo("Value");
  }

  @Test
  void pluralAcronymsStayTogether() {
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).member("URLs")).isEqualTo("urls");
    assertThat(NameStrategy.forLanguage(PYTHON).member("URLs")).isEqualTo("urls");
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).file("URLs")).isEqualTo("urls");
    assertThat(NameStrategy.forLanguage(JAVA).file("URLs")).isEqualTo("Urls");
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).member("userIDs")).isEqualTo("userIds");
    assertThat(NameStrategy.forLanguage(PYTHON).member("userIDs")).isEqualTo("user_ids");
  }

  @Test
  void typeScriptAndJavaReservedWordsAddedInReview() {
    var ts = NameStrategy.forLanguage(TYPESCRIPT);
    assertThat(ts.member("await")).isEqualTo("await_");
    assertThat(ts.member("arguments")).isEqualTo("arguments_");
    assertThat(ts.member("eval")).isEqualTo("eval_");
    assertThat(NameStrategy.forLanguage(JAVA).member("yield")).isEqualTo("yield_");
  }

  @Test
  void csharpMembersAndTypesArePascalCase() {
    var cs = NameStrategy.forLanguage(CSHARP);
    assertThat(cs.member("pet_id")).isEqualTo("PetId");
    assertThat(cs.type("list-pets")).isEqualTo("ListPets");
  }

  @Test
  void csharpEscapesKeywordsWithAt() {
    assertThat(NameStrategy.forLanguage(CSHARP).member("class"))
        .isEqualTo("Class"); // Pascal, never a keyword
    assertThat(NameStrategy.forLanguage(CSHARP).type("2fa")).isEqualTo("_2fa");
  }

  @Test
  void existingLanguagesAreUnchangedByCsharp() {
    assertThat(NameStrategy.forLanguage(JAVA).member("pet_id")).isEqualTo("petId");
    assertThat(NameStrategy.forLanguage(PYTHON).file("PetStore")).isEqualTo("pet_store");
  }

  @ParameterizedTest
  @CsvSource({
    "CSHARP, class, true",
    "CSHARP, string, true",
    "CSHARP, Class, false",
    "CSHARP, Task, false"
  })
  void csharpKeywords(Language language, String name, boolean reserved) {
    assertThat(NameStrategy.forLanguage(language).isReserved(name)).isEqualTo(reserved);
  }

  @Test
  void goMembersAndTypesAreExported() {
    var go = NameStrategy.forLanguage(GO);
    assertThat(go.member("pet_id")).isEqualTo("PetId");
    assertThat(go.type("list-pets")).isEqualTo("ListPets");
    assertThat(go.member("class")).isEqualTo("Class");
    assertThat(go.member("2fa")).isEqualTo("X2fa");
    assertThat(go.type("2fa")).isEqualTo("X2fa");
  }

  @Test
  void goFilesAreSnakeCase() {
    var go = NameStrategy.forLanguage(GO);
    assertThat(go.file("Pet Store")).isEqualTo("pet_store");
    assertThat(go.file("HTTPServer")).isEqualTo("http_server");
  }

  @Test
  void existingLanguagesAreUnchangedByGo() {
    assertThat(NameStrategy.forLanguage(JAVA).file("pet store")).isEqualTo("PetStore");
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).member("2fa")).isEqualTo("_2fa");
  }

  @ParameterizedTest
  @CsvSource({"type, true", "func, true", "Type, false", "string, false"})
  void goReservedWords(String name, boolean reserved) {
    assertThat(NameStrategy.forLanguage(GO).isReserved(name)).isEqualTo(reserved);
  }

  @Test
  void kotlinMembersAreCamelCaseAndTypesPascal() {
    var kt = NameStrategy.forLanguage(KOTLIN);
    assertThat(kt.member("pet_id")).isEqualTo("petId");
    assertThat(kt.type("list-pets")).isEqualTo("ListPets");
    assertThat(kt.file("list-pets")).isEqualTo("ListPets");
  }

  @Test
  void existingLanguagesAreUnchangedByKotlin() {
    assertThat(NameStrategy.forLanguage(JAVA).member("pet_id")).isEqualTo("petId");
    assertThat(NameStrategy.forLanguage(TYPESCRIPT).file("HTTPServer")).isEqualTo("http-server");
  }

  @Test
  void kotlinKeywordsAreBackticked() {
    var kt = NameStrategy.forLanguage(KOTLIN);
    assertThat(kt.member("class")).isEqualTo("`class`");
    assertThat(kt.member("value")).isEqualTo("`value`"); // soft keyword
  }

  @ParameterizedTest
  @CsvSource({
    "KOTLIN, fun, true",
    "KOTLIN, when, true",
    "KOTLIN, value, true",
    "KOTLIN, Fun, false"
  })
  void kotlinReservedWords(Language language, String name, boolean reserved) {
    assertThat(NameStrategy.forLanguage(language).isReserved(name)).isEqualTo(reserved);
  }
}
