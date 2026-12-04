package contract

import (
	"encoding/json"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/google/jsonschema-go/jsonschema"
)

var contractDir = filepath.Join("..", "..", "docs", "book-source-v1")

func readJSON(t *testing.T, name string, dst any) {
	t.Helper()
	raw, err := os.ReadFile(filepath.Join(contractDir, name))
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(raw, dst); err != nil {
		t.Fatalf("%s: %v", name, err)
	}
}

func TestSourceContract(t *testing.T) {
	var schema jsonschema.Schema
	readJSON(t, "source.schema.json", &schema)
	resolved, err := schema.Resolve(&jsonschema.ResolveOptions{ValidateDefaults: true})
	if err != nil {
		t.Fatal(err)
	}

	for _, name := range []string{"portable-import", "portable-common", "portable-popular", "portable-options", "portable-html-all", "portable-rewrites"} {
		t.Run(name, func(t *testing.T) {
			var fixture struct{ Expected map[string]any }
			readJSON(t, filepath.Join("fixtures", name+".json"), &fixture)
			if err := resolved.Validate(fixture.Expected); err != nil {
				t.Fatal(err)
			}
		})
	}

	for _, name := range []string{"html", "catalog", "ai-generated"} {
		t.Run(name, func(t *testing.T) {
			var fixture struct {
				Source map[string]any
				Cases  []struct {
					ID        string
					Operation string
					Input     map[string]any
					Expected  map[string]any
					Exchanges []struct {
						Request struct {
							Method string
							URL    string
						}
						Response struct {
							Body    string
							Headers map[string]string
						}
					}
				}
			}
			readJSON(t, filepath.Join("fixtures", name+".json"), &fixture)
			if err := resolved.Validate(fixture.Source); err != nil {
				t.Fatal(err)
			}
			seen := make(map[string]bool)
			for _, example := range fixture.Cases {
				t.Run(example.ID, func(t *testing.T) {
					if example.ID == "" || seen[example.ID] {
						t.Fatal("empty or duplicate replay case ID")
					}
					seen[example.ID] = true
					if len(example.Exchanges) == 0 || len(example.Input) == 0 || len(example.Expected) == 0 {
						t.Fatal("replay case needs input, exchanges and expected output")
					}
					switch example.Operation {
					case "search", "discover", "toc", "content":
					default:
						t.Fatalf("unexpected replay operation %q", example.Operation)
					}
					for _, exchange := range example.Exchanges {
						request := exchange.Request
						target, err := url.Parse(request.URL)
						if err != nil || target.Scheme != "https" || !strings.HasSuffix(target.Hostname(), ".test") || target.Fragment != "" {
							t.Fatalf("replay URL must use https, a .test host and no fragment: %q", request.URL)
						}
						if request.Method != "GET" && request.Method != "POST" {
							t.Fatalf("unexpected request method: %q", request.Method)
						}
						response := exchange.Response
						if response.Headers["Content-Type"] == "application/json" && !json.Valid([]byte(response.Body)) {
							t.Fatalf("invalid JSON response for %s", request.URL)
						}
					}
				})
			}
			if len(seen) == 0 {
				t.Fatal("fixture has no replay cases")
			}
		})
	}

	var rejected struct {
		Base  map[string]any
		Cases []struct {
			ID       string
			Set      map[string]any
			Remove   []string
			Expected struct{ Code, Path string }
		}
	}
	readJSON(t, filepath.Join("fixtures", "rejected.json"), &rejected)
	if err := resolved.Validate(rejected.Base); err != nil {
		t.Fatalf("baseline URL-only rule: %v", err)
	}
	if len(rejected.Cases) == 0 {
		t.Fatal("fixture has no rejection cases")
	}
	for _, example := range rejected.Cases {
		t.Run(example.ID, func(t *testing.T) {
			if example.Expected.Code == "" || example.Expected.Path == "" {
				t.Fatal("rejection case needs an error code and path")
			}
			source := make(map[string]any, len(rejected.Base))
			for key, value := range rejected.Base {
				source[key] = value
			}
			for _, key := range example.Remove {
				delete(source, key)
			}
			for key, value := range example.Set {
				source[key] = value
			}
			if err := resolved.Validate(source); err == nil {
				t.Fatal("schema accepted a source that should be rejected")
			}
		})
	}
}
